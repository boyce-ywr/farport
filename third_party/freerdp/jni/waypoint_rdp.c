/*
 * Waypoint 的 RDP JNI 层：在 FreeRDP 3.x 之上包一层最小的客户端。
 *
 * 能力（v1）：NLA/CredSSP + TLS、单显示器、GDI 软件渲染（含 RDPGFX 通道）、文本剪贴板双向、鼠标键盘注入。
 * 线程：每个会话一条 FreeRDP 线程（连接 + 事件循环）；Java 侧的输入调用只入队并触发事件，由会话线程发出，
 *       所以 Java 侧任何线程都可以调输入接口。所有 Java 回调都在会话线程上发生。
 *
 * 对应的 Kotlin 类：com.ywr.waypoint.core.rdp.RdpNative（方法名改动要两边一起改，R8 规则见 :core:rdp）。
 *
 * Copyright 2026 Waypoint authors. Licensed under the Apache License, Version 2.0.
 */
#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <pthread.h>
#include <string.h>
#include <stdlib.h>

#include <freerdp/freerdp.h>
#include <freerdp/client.h>
#include <freerdp/client/cmdline.h>
#include <freerdp/client/channels.h>
#include <freerdp/client/cliprdr.h>
#include <freerdp/channels/channels.h>
#include <freerdp/gdi/gdi.h>
#include <freerdp/gdi/gfx.h>
#include <freerdp/version.h>
#include <winpr/synch.h>
#include <winpr/thread.h>
#include <winpr/string.h>

#define LOG_TAG "waypoint-rdp"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

enum { EV_MOUSE = 1, EV_KEY = 2, EV_UNICODE = 3, EV_CLIPBOARD = 4 };

typedef struct
{
	int type;
	UINT16 flags;
	UINT16 a;
	UINT16 b;
} wpEvent;

#define QUEUE_SIZE 1024

typedef struct
{
	rdpClientContext common;

	jobject callback; /* 全局引用 */
	HANDLE inputEvent;
	pthread_mutex_t lock;
	wpEvent queue[QUEUE_SIZE];
	int qhead, qtail;

	CliprdrClientContext* cliprdr;
	char* localText; /* UTF-8，待发给服务端的本地剪贴板 */
	UINT32 requestedFormat;
	BOOL clipboardReady;

	HANDLE thread;
} wpContext;

/* JNI_OnLoad 由 WinPR（winpr/libwinpr/utils/android.c）提供，它把 JavaVM 存在 jniVm 里 */
extern JavaVM* jniVm;
#define gVm jniVm
static jmethodID mOnConnected, mOnResize, mOnUpdate, mOnAuthenticate, mOnVerifyCertificate,
    mOnClipboard, mOnDisconnected;

/* 拿当前线程的 JNIEnv；会话线程第一次回调时挂到 JVM 上，线程结束前再摘掉。 */
static JNIEnv* attach(BOOL* attached)
{
	JNIEnv* env = NULL;
	*attached = FALSE;
	if ((*gVm)->GetEnv(gVm, (void**)&env, JNI_VERSION_1_6) == JNI_EDETACHED)
	{
		if ((*gVm)->AttachCurrentThread(gVm, &env, NULL) != 0)
			return NULL;
		*attached = TRUE;
	}
	return env;
}

static void detach(BOOL attached)
{
	if (attached)
		(*gVm)->DetachCurrentThread(gVm);
}

static jstring jstr(JNIEnv* env, const char* s)
{
	return s ? (*env)->NewStringUTF(env, s) : NULL;
}

static void check_exception(JNIEnv* env)
{
	if ((*env)->ExceptionCheck(env))
	{
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
}

/* ---------------- 输入队列 ---------------- */

static void push_event(wpContext* ctx, int type, UINT16 flags, UINT16 a, UINT16 b)
{
	pthread_mutex_lock(&ctx->lock);
	int next = (ctx->qtail + 1) % QUEUE_SIZE;
	if (next != ctx->qhead) /* 满了就丢（只可能是大量鼠标移动） */
	{
		ctx->queue[ctx->qtail] = (wpEvent){ type, flags, a, b };
		ctx->qtail = next;
	}
	pthread_mutex_unlock(&ctx->lock);
	SetEvent(ctx->inputEvent);
}

static UINT send_client_format_list(wpContext* ctx);

static BOOL drain_events(wpContext* ctx)
{
	rdpInput* input = ctx->common.context.input;
	for (;;)
	{
		wpEvent ev;
		pthread_mutex_lock(&ctx->lock);
		if (ctx->qhead == ctx->qtail)
		{
			ResetEvent(ctx->inputEvent);
			pthread_mutex_unlock(&ctx->lock);
			return TRUE;
		}
		ev = ctx->queue[ctx->qhead];
		ctx->qhead = (ctx->qhead + 1) % QUEUE_SIZE;
		pthread_mutex_unlock(&ctx->lock);

		BOOL ok = TRUE;
		switch (ev.type)
		{
			case EV_MOUSE:
				ok = freerdp_input_send_mouse_event(input, ev.flags, ev.a, ev.b);
				break;
			case EV_KEY:
				ok = freerdp_input_send_keyboard_event_ex(input, ev.flags != 0, FALSE, ev.a);
				break;
			case EV_UNICODE:
				/* 服务端不支持 Unicode 键盘事件时（比如 FreeRDP shadow），发了会被当成错误：直接丢掉，
				 * Kotlin 侧会先查 nativeUnicodeSupported，改发扫描码 */
				if (freerdp_settings_get_bool(ctx->common.context.settings, FreeRDP_UnicodeInput))
					ok = freerdp_input_send_unicode_keyboard_event(input, ev.flags, ev.a);
				break;
			case EV_CLIPBOARD:
				if (ctx->clipboardReady)
					send_client_format_list(ctx);
				break;
			default:
				break;
		}
		/* 单个输入事件发送失败不断开会话；真断了由 freerdp_check_event_handles 发现 */
		if (!ok)
			LOGE("input event %d failed", ev.type);
	}
}

/* ---------------- 剪贴板（cliprdr，只做 CF_UNICODETEXT） ---------------- */

static UINT send_client_format_list(wpContext* ctx)
{
	CliprdrClientContext* cliprdr = ctx->cliprdr;
	if (!cliprdr)
		return ERROR_INVALID_PARAMETER;
	CLIPRDR_FORMAT formats[1] = { 0 };
	CLIPRDR_FORMAT_LIST list = { 0 };
	list.common.msgType = CB_FORMAT_LIST;
	pthread_mutex_lock(&ctx->lock);
	BOOL has = ctx->localText != NULL;
	pthread_mutex_unlock(&ctx->lock);
	if (has)
	{
		formats[0].formatId = CF_UNICODETEXT;
		list.numFormats = 1;
		list.formats = formats;
	}
	return cliprdr->ClientFormatList(cliprdr, &list);
}

static UINT cb_monitor_ready(CliprdrClientContext* cliprdr, const CLIPRDR_MONITOR_READY* ready)
{
	(void)ready;
	wpContext* ctx = (wpContext*)cliprdr->custom;
	CLIPRDR_CAPABILITIES caps = { 0 };
	CLIPRDR_GENERAL_CAPABILITY_SET general = { 0 };
	caps.cCapabilitiesSets = 1;
	caps.capabilitySets = (CLIPRDR_CAPABILITY_SET*)&general;
	general.capabilitySetType = CB_CAPSTYPE_GENERAL;
	general.capabilitySetLength = 12;
	general.version = CB_CAPS_VERSION_2;
	general.generalFlags = CB_USE_LONG_FORMAT_NAMES;
	UINT rc = cliprdr->ClientCapabilities(cliprdr, &caps);
	if (rc != CHANNEL_RC_OK)
		return rc;
	ctx->clipboardReady = TRUE;
	return send_client_format_list(ctx);
}

static UINT cb_server_capabilities(CliprdrClientContext* cliprdr, const CLIPRDR_CAPABILITIES* caps)
{
	(void)cliprdr;
	(void)caps;
	return CHANNEL_RC_OK;
}

static UINT cb_server_format_list(CliprdrClientContext* cliprdr, const CLIPRDR_FORMAT_LIST* list)
{
	wpContext* ctx = (wpContext*)cliprdr->custom;
	CLIPRDR_FORMAT_LIST_RESPONSE resp = { 0 };
	resp.common.msgType = CB_FORMAT_LIST_RESPONSE;
	resp.common.msgFlags = CB_RESPONSE_OK;
	UINT rc = cliprdr->ClientFormatListResponse(cliprdr, &resp);
	if (rc != CHANNEL_RC_OK)
		return rc;
	UINT32 want = 0;
	for (UINT32 i = 0; i < list->numFormats; i++)
	{
		if (list->formats[i].formatId == CF_UNICODETEXT)
			want = CF_UNICODETEXT;
		else if (list->formats[i].formatId == CF_TEXT && want == 0)
			want = CF_TEXT;
	}
	if (want == 0)
		return CHANNEL_RC_OK;
	CLIPRDR_FORMAT_DATA_REQUEST req = { 0 };
	req.common.msgType = CB_FORMAT_DATA_REQUEST;
	req.requestedFormatId = want;
	ctx->requestedFormat = want;
	return cliprdr->ClientFormatDataRequest(cliprdr, &req);
}

static UINT cb_server_format_list_response(CliprdrClientContext* cliprdr,
                                           const CLIPRDR_FORMAT_LIST_RESPONSE* resp)
{
	(void)cliprdr;
	(void)resp;
	return CHANNEL_RC_OK;
}

static UINT cb_server_format_data_request(CliprdrClientContext* cliprdr,
                                          const CLIPRDR_FORMAT_DATA_REQUEST* req)
{
	wpContext* ctx = (wpContext*)cliprdr->custom;
	CLIPRDR_FORMAT_DATA_RESPONSE resp = { 0 };
	resp.common.msgType = CB_FORMAT_DATA_RESPONSE;
	WCHAR* wide = NULL;
	size_t wlen = 0;
	pthread_mutex_lock(&ctx->lock);
	if (ctx->localText && req->requestedFormatId == CF_UNICODETEXT)
		wide = ConvertUtf8ToWCharAlloc(ctx->localText, &wlen);
	pthread_mutex_unlock(&ctx->lock);
	if (wide)
	{
		resp.common.msgFlags = CB_RESPONSE_OK;
		resp.common.dataLen = (UINT32)((wlen + 1) * sizeof(WCHAR));
		resp.requestedFormatData = (const BYTE*)wide;
	}
	else
	{
		resp.common.msgFlags = CB_RESPONSE_FAIL;
	}
	UINT rc = cliprdr->ClientFormatDataResponse(cliprdr, &resp);
	free(wide);
	return rc;
}

static UINT cb_server_format_data_response(CliprdrClientContext* cliprdr,
                                           const CLIPRDR_FORMAT_DATA_RESPONSE* resp)
{
	wpContext* ctx = (wpContext*)cliprdr->custom;
	if (resp->common.msgFlags != CB_RESPONSE_OK || !resp->requestedFormatData)
		return CHANNEL_RC_OK;
	char* utf8 = NULL;
	if (ctx->requestedFormat == CF_UNICODETEXT)
	{
		size_t n = resp->common.dataLen / sizeof(WCHAR);
		utf8 = ConvertWCharNToUtf8Alloc((const WCHAR*)resp->requestedFormatData, n, NULL);
	}
	else
	{
		utf8 = strndup((const char*)resp->requestedFormatData, resp->common.dataLen);
	}
	if (!utf8)
		return CHANNEL_RC_OK;
	BOOL attached;
	JNIEnv* env = attach(&attached);
	if (env)
	{
		jstring s = (*env)->NewStringUTF(env, utf8);
		(*env)->CallVoidMethod(env, ctx->callback, mOnClipboard, s);
		check_exception(env);
		(*env)->DeleteLocalRef(env, s);
	}
	detach(attached);
	free(utf8);
	return CHANNEL_RC_OK;
}

static void cliprdr_init(wpContext* ctx, CliprdrClientContext* cliprdr)
{
	ctx->cliprdr = cliprdr;
	cliprdr->custom = ctx;
	cliprdr->MonitorReady = cb_monitor_ready;
	cliprdr->ServerCapabilities = cb_server_capabilities;
	cliprdr->ServerFormatList = cb_server_format_list;
	cliprdr->ServerFormatListResponse = cb_server_format_list_response;
	cliprdr->ServerFormatDataRequest = cb_server_format_data_request;
	cliprdr->ServerFormatDataResponse = cb_server_format_data_response;
}

static void on_channel_connected(void* context, const ChannelConnectedEventArgs* e)
{
	wpContext* ctx = (wpContext*)context;
	if (strcmp(e->name, CLIPRDR_SVC_CHANNEL_NAME) == 0)
		cliprdr_init(ctx, (CliprdrClientContext*)e->pInterface);
	else
		freerdp_client_OnChannelConnectedEventHandler(context, e);
}

static void on_channel_disconnected(void* context, const ChannelDisconnectedEventArgs* e)
{
	wpContext* ctx = (wpContext*)context;
	if (strcmp(e->name, CLIPRDR_SVC_CHANNEL_NAME) == 0)
	{
		ctx->cliprdr = NULL;
		ctx->clipboardReady = FALSE;
	}
	else
		freerdp_client_OnChannelDisconnectedEventHandler(context, e);
}

/* ---------------- 画面 ---------------- */

static BOOL wp_begin_paint(rdpContext* context)
{
	rdpGdi* gdi = context->gdi;
	gdi->primary->hdc->hwnd->invalid->null = TRUE;
	gdi->primary->hdc->hwnd->ninvalid = 0;
	return TRUE;
}

static BOOL wp_end_paint(rdpContext* context)
{
	wpContext* ctx = (wpContext*)context;
	rdpGdi* gdi = context->gdi;
	if (!gdi || !gdi->primary || !gdi->primary->hdc || !gdi->primary->hdc->hwnd)
		return TRUE;
	HGDI_WND hwnd = gdi->primary->hdc->hwnd;
	if (hwnd->ninvalid < 1 || hwnd->invalid->null)
		return TRUE;
	INT32 x1 = hwnd->cinvalid[0].x, y1 = hwnd->cinvalid[0].y;
	INT32 x2 = x1 + hwnd->cinvalid[0].w, y2 = y1 + hwnd->cinvalid[0].h;
	for (INT32 i = 1; i < hwnd->ninvalid; i++)
	{
		const GDI_RGN* r = &hwnd->cinvalid[i];
		if (r->x < x1) x1 = r->x;
		if (r->y < y1) y1 = r->y;
		if (r->x + r->w > x2) x2 = r->x + r->w;
		if (r->y + r->h > y2) y2 = r->y + r->h;
	}
	if (x1 < 0) x1 = 0;
	if (y1 < 0) y1 = 0;
	if (x2 > (INT32)gdi->width) x2 = (INT32)gdi->width;
	if (y2 > (INT32)gdi->height) y2 = (INT32)gdi->height;
	hwnd->invalid->null = TRUE;
	hwnd->ninvalid = 0;
	if (x2 <= x1 || y2 <= y1)
		return TRUE;
	BOOL attached;
	JNIEnv* env = attach(&attached);
	if (env)
	{
		(*env)->CallVoidMethod(env, ctx->callback, mOnUpdate, x1, y1, x2 - x1, y2 - y1);
		check_exception(env);
	}
	detach(attached);
	return TRUE;
}

static BOOL wp_desktop_resize(rdpContext* context)
{
	wpContext* ctx = (wpContext*)context;
	UINT32 w = freerdp_settings_get_uint32(context->settings, FreeRDP_DesktopWidth);
	UINT32 h = freerdp_settings_get_uint32(context->settings, FreeRDP_DesktopHeight);
	if (context->gdi && !gdi_resize(context->gdi, w, h))
		return FALSE;
	BOOL attached;
	JNIEnv* env = attach(&attached);
	if (env)
	{
		(*env)->CallVoidMethod(env, ctx->callback, mOnResize, (jint)w, (jint)h);
		check_exception(env);
	}
	detach(attached);
	return TRUE;
}

/* ---------------- 连接回调 ---------------- */

static BOOL wp_pre_connect(freerdp* instance)
{
	rdpContext* context = instance->context;
	if (PubSub_SubscribeChannelConnected(context->pubSub, on_channel_connected) < 0)
		return FALSE;
	if (PubSub_SubscribeChannelDisconnected(context->pubSub, on_channel_disconnected) < 0)
		return FALSE;
	(void)freerdp_settings_set_uint32(context->settings, FreeRDP_OsMajorType, OSMAJORTYPE_ANDROID);
	(void)freerdp_settings_set_uint32(context->settings, FreeRDP_OsMinorType, OSMINORTYPE_UNSPECIFIED);
	return TRUE;
}

static BOOL wp_post_connect(freerdp* instance)
{
	rdpContext* context = instance->context;
	wpContext* ctx = (wpContext*)context;
	/* RGBA32 的内存排列（R G B A）与 Android ARGB_8888 位图一致，拷贝时逐行 memcpy */
	if (!gdi_init(instance, PIXEL_FORMAT_RGBA32))
		return FALSE;
	context->update->BeginPaint = wp_begin_paint;
	context->update->EndPaint = wp_end_paint;
	context->update->DesktopResize = wp_desktop_resize;
	BOOL attached;
	JNIEnv* env = attach(&attached);
	if (env)
	{
		(*env)->CallVoidMethod(env, ctx->callback, mOnConnected, (jint)context->gdi->width,
		                       (jint)context->gdi->height);
		check_exception(env);
	}
	detach(attached);
	return TRUE;
}

static void wp_post_disconnect(freerdp* instance)
{
	gdi_free(instance);
}

static void wp_post_final_disconnect(freerdp* instance)
{
	PubSub_UnsubscribeChannelConnected(instance->context->pubSub, on_channel_connected);
	PubSub_UnsubscribeChannelDisconnected(instance->context->pubSub, on_channel_disconnected);
}

/* 凭据缺失 / NLA 失败重试时问 Java：返回 [user, domain, password] 或 null（取消）。 */
static BOOL wp_authenticate_ex(freerdp* instance, char** username, char** password, char** domain,
                               rdp_auth_reason reason)
{
	wpContext* ctx = (wpContext*)instance->context;
	if (reason != AUTH_NLA && reason != AUTH_TLS && reason != AUTH_RDP)
		return FALSE;
	/* 已经有完整凭据就直接用（第一次连接时由 Java 预先填好） */
	if (*username && **username && *password && **password)
		return TRUE;
	BOOL attached;
	JNIEnv* env = attach(&attached);
	BOOL ok = FALSE;
	if (env)
	{
		jstring ju = jstr(env, *username);
		jstring jd = jstr(env, *domain);
		jobjectArray res = (jobjectArray)(*env)->CallObjectMethod(env, ctx->callback, mOnAuthenticate,
		                                                          ju, jd, (jint)reason);
		check_exception(env);
		if (res && (*env)->GetArrayLength(env, res) == 3)
		{
			char** outs[3] = { username, domain, password };
			for (int i = 0; i < 3; i++)
			{
				jstring s = (jstring)(*env)->GetObjectArrayElement(env, res, i);
				free(*outs[i]);
				*outs[i] = NULL;
				if (s)
				{
					const char* c = (*env)->GetStringUTFChars(env, s, NULL);
					*outs[i] = _strdup(c);
					(*env)->ReleaseStringUTFChars(env, s, c);
					(*env)->DeleteLocalRef(env, s);
				}
			}
			ok = TRUE;
		}
	}
	detach(attached);
	return ok;
}

static DWORD verify(freerdp* instance, const char* host, UINT16 port, const char* cn,
                    const char* subject, const char* issuer, const char* fp, const char* oldFp,
                    DWORD flags)
{
	wpContext* ctx = (wpContext*)instance->context;
	BOOL attached;
	JNIEnv* env = attach(&attached);
	jint res = 0;
	if (env)
	{
		res = (*env)->CallIntMethod(env, ctx->callback, mOnVerifyCertificate, jstr(env, host),
		                            (jint)port, jstr(env, cn), jstr(env, subject),
		                            jstr(env, issuer), jstr(env, fp), jstr(env, oldFp),
		                            (jint)flags);
		check_exception(env);
	}
	detach(attached);
	return (DWORD)res;
}

static DWORD wp_verify_certificate_ex(freerdp* instance, const char* host, UINT16 port,
                                      const char* common_name, const char* subject,
                                      const char* issuer, const char* fingerprint, DWORD flags)
{
	return verify(instance, host, port, common_name, subject, issuer, fingerprint, NULL, flags);
}

static DWORD wp_verify_changed_certificate_ex(freerdp* instance, const char* host, UINT16 port,
                                              const char* common_name, const char* subject,
                                              const char* issuer, const char* new_fingerprint,
                                              const char* old_subject, const char* old_issuer,
                                              const char* old_fingerprint, DWORD flags)
{
	(void)old_subject;
	(void)old_issuer;
	return verify(instance, host, port, common_name, subject, issuer, new_fingerprint,
	              old_fingerprint, flags | VERIFY_CERT_FLAG_CHANGED);
}

static int wp_logon_error_info(freerdp* instance, UINT32 data, UINT32 type)
{
	(void)instance;
	LOGI("logon error info %s [%s]", freerdp_get_logon_error_info_data(data),
	     freerdp_get_logon_error_info_type(type));
	return 1;
}

/* ---------------- 会话线程 ---------------- */

static DWORD WINAPI session_thread(LPVOID arg)
{
	freerdp* instance = (freerdp*)arg;
	rdpContext* context = instance->context;
	wpContext* ctx = (wpContext*)context;
	UINT32 error = 0;

	if (freerdp_client_start(context) != CHANNEL_RC_OK)
	{
		error = FREERDP_ERROR_CONNECT_FAILED;
		goto out;
	}
	if (!freerdp_connect(instance))
	{
		error = freerdp_get_last_error(context);
		if (error == 0)
			error = FREERDP_ERROR_CONNECT_FAILED;
		goto stop;
	}
	while (!freerdp_shall_disconnect_context(context))
	{
		HANDLE handles[MAXIMUM_WAIT_OBJECTS];
		DWORD n = 0;
		handles[n++] = ctx->inputEvent;
		DWORD tmp = freerdp_get_event_handles(context, &handles[n], ARRAYSIZE(handles) - n);
		if (tmp == 0)
			break;
		n += tmp;
		if (WaitForMultipleObjects(n, handles, FALSE, INFINITE) == WAIT_FAILED)
			break;
		if (!freerdp_check_event_handles(context))
		{
			error = freerdp_get_last_error(context);
			break;
		}
		if (!drain_events(ctx))
		{
			error = freerdp_get_last_error(context);
			break;
		}
	}
	freerdp_disconnect(instance);
stop:
	freerdp_client_stop(context);
out:
	{
		BOOL attached;
		JNIEnv* env = attach(&attached);
		if (env)
		{
			const char* msg = error ? freerdp_get_last_error_string(error) : NULL;
			const char* name = error ? freerdp_get_last_error_name(error) : NULL;
			char buf[512];
			if (error)
				snprintf(buf, sizeof(buf), "%s (%s)", msg ? msg : "", name ? name : "");
			(*env)->CallVoidMethod(env, ctx->callback, mOnDisconnected, (jint)error,
			                       error ? (*env)->NewStringUTF(env, buf) : NULL);
			check_exception(env);
		}
		detach(attached);
	}
	return error;
}

static BOOL wp_client_new(freerdp* instance, rdpContext* context)
{
	wpContext* ctx = (wpContext*)context;
	instance->PreConnect = wp_pre_connect;
	instance->PostConnect = wp_post_connect;
	instance->PostDisconnect = wp_post_disconnect;
	instance->PostFinalDisconnect = wp_post_final_disconnect;
	instance->AuthenticateEx = wp_authenticate_ex;
	instance->VerifyCertificateEx = wp_verify_certificate_ex;
	instance->VerifyChangedCertificateEx = wp_verify_changed_certificate_ex;
	instance->LogonErrorInfo = wp_logon_error_info;
	ctx->inputEvent = CreateEvent(NULL, TRUE, FALSE, NULL);
	pthread_mutex_init(&ctx->lock, NULL);
	return ctx->inputEvent != NULL;
}

static void wp_client_free(freerdp* instance, rdpContext* context)
{
	(void)instance;
	wpContext* ctx = (wpContext*)context;
	if (ctx->inputEvent)
		CloseHandle(ctx->inputEvent);
	pthread_mutex_destroy(&ctx->lock);
	free(ctx->localText);
}

static int entry(RDP_CLIENT_ENTRY_POINTS* ep)
{
	ZeroMemory(ep, sizeof(RDP_CLIENT_ENTRY_POINTS));
	ep->Version = RDP_CLIENT_INTERFACE_VERSION;
	ep->Size = sizeof(RDP_CLIENT_ENTRY_POINTS_V1);
	ep->ContextSize = sizeof(wpContext);
	ep->ClientNew = wp_client_new;
	ep->ClientFree = wp_client_free;
	return 0;
}

/* ---------------- JNI ---------------- */

#define JNI(ret, name) JNIEXPORT ret JNICALL Java_com_ywr_waypoint_core_rdp_RdpNative_##name

JNI(jstring, nativeVersion)(JNIEnv* env, jclass cls)
{
	(void)cls;
	return (*env)->NewStringUTF(env, freerdp_get_version_string());
}

JNI(jlong, nativeNew)(JNIEnv* env, jclass cls, jobject callback, jstring configDir)
{
	(void)cls;
	jclass cb = (*env)->GetObjectClass(env, callback);
	mOnConnected = (*env)->GetMethodID(env, cb, "onConnected", "(II)V");
	mOnResize = (*env)->GetMethodID(env, cb, "onResize", "(II)V");
	mOnUpdate = (*env)->GetMethodID(env, cb, "onUpdate", "(IIII)V");
	mOnAuthenticate = (*env)->GetMethodID(env, cb, "onAuthenticate",
	                                      "(Ljava/lang/String;Ljava/lang/String;I)[Ljava/lang/String;");
	mOnVerifyCertificate = (*env)->GetMethodID(
	    env, cb, "onVerifyCertificate",
	    "(Ljava/lang/String;ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/"
	    "String;Ljava/lang/String;I)I");
	mOnClipboard = (*env)->GetMethodID(env, cb, "onClipboard", "(Ljava/lang/String;)V");
	mOnDisconnected = (*env)->GetMethodID(env, cb, "onDisconnected", "(ILjava/lang/String;)V");
	if (!mOnConnected || !mOnResize || !mOnUpdate || !mOnAuthenticate || !mOnVerifyCertificate ||
	    !mOnClipboard || !mOnDisconnected)
		return 0;

	/* Android 进程没有 HOME/TMPDIR：WinPR 的 GetKnownPath 拿不到会让 context_new 失败，这里指向应用私有目录 */
	const char* dir = (*env)->GetStringUTFChars(env, configDir, NULL);
	setenv("HOME", dir, 1);
	if (!getenv("TMPDIR"))
		setenv("TMPDIR", dir, 1);
	RDP_CLIENT_ENTRY_POINTS ep;
	entry(&ep);
	rdpContext* context = freerdp_client_context_new(&ep);
	if (!context)
	{
		LOGE("freerdp_client_context_new failed (config %s)", dir);
		(*env)->ReleaseStringUTFChars(env, configDir, dir);
		return 0;
	}
	wpContext* ctx = (wpContext*)context;
	ctx->callback = (*env)->NewGlobalRef(env, callback);
	(void)freerdp_settings_set_string(context->settings, FreeRDP_ConfigPath, dir);
	(*env)->ReleaseStringUTFChars(env, configDir, dir);
	return (jlong)(intptr_t)context;
}

/* 返回 0 表示线程已启动；否则是命令行解析的错误码（负数）。 */
JNI(jint, nativeConnect)(JNIEnv* env, jclass cls, jlong handle, jobjectArray args, jbyteArray password)
{
	(void)cls;
	rdpContext* context = (rdpContext*)(intptr_t)handle;
	wpContext* ctx = (wpContext*)context;
	int argc = (*env)->GetArrayLength(env, args) + 1;
	char** argv = calloc((size_t)argc, sizeof(char*));
	argv[0] = _strdup("waypoint");
	for (int i = 1; i < argc; i++)
	{
		jstring s = (jstring)(*env)->GetObjectArrayElement(env, args, i - 1);
		const char* c = (*env)->GetStringUTFChars(env, s, NULL);
		argv[i] = _strdup(c);
		(*env)->ReleaseStringUTFChars(env, s, c);
		(*env)->DeleteLocalRef(env, s);
	}
	int status = freerdp_client_settings_parse_command_line(context->settings, argc, argv, FALSE);
	for (int i = 0; i < argc; i++)
		free(argv[i]);
	free(argv);
	if (status != 0)
		return status < 0 ? status : -status;

	if (password)
	{
		jsize n = (*env)->GetArrayLength(env, password);
		char* pw = calloc((size_t)n + 1, 1);
		(*env)->GetByteArrayRegion(env, password, 0, n, (jbyte*)pw);
		(void)freerdp_settings_set_string(context->settings, FreeRDP_Password, pw);
		memset(pw, 0, (size_t)n);
		free(pw);
	}
	ctx->thread = CreateThread(NULL, 0, session_thread, context->instance, 0, NULL);
	return ctx->thread ? 0 : -1000;
}

JNI(void, nativeDisconnect)(JNIEnv* env, jclass cls, jlong handle)
{
	(void)env;
	(void)cls;
	rdpContext* context = (rdpContext*)(intptr_t)handle;
	freerdp_abort_connect_context(context);
	SetEvent(((wpContext*)context)->inputEvent);
}

JNI(void, nativeFree)(JNIEnv* env, jclass cls, jlong handle)
{
	(void)cls;
	rdpContext* context = (rdpContext*)(intptr_t)handle;
	wpContext* ctx = (wpContext*)context;
	freerdp_abort_connect_context(context);
	if (ctx->thread)
	{
		WaitForSingleObject(ctx->thread, INFINITE);
		CloseHandle(ctx->thread);
		ctx->thread = NULL;
	}
	jobject cb = ctx->callback;
	freerdp_client_context_free(context);
	(*env)->DeleteGlobalRef(env, cb);
}

JNI(void, nativeMouse)(JNIEnv* env, jclass cls, jlong handle, jint flags, jint x, jint y)
{
	(void)env;
	(void)cls;
	push_event((wpContext*)(intptr_t)handle, EV_MOUSE, (UINT16)flags, (UINT16)x, (UINT16)y);
}

JNI(void, nativeKey)(JNIEnv* env, jclass cls, jlong handle, jint scancode, jboolean down)
{
	(void)env;
	(void)cls;
	push_event((wpContext*)(intptr_t)handle, EV_KEY, down ? 1 : 0, (UINT16)scancode, 0);
}

JNI(void, nativeUnicode)(JNIEnv* env, jclass cls, jlong handle, jint code, jboolean down)
{
	(void)env;
	(void)cls;
	push_event((wpContext*)(intptr_t)handle, EV_UNICODE, down ? 0 : KBD_FLAGS_RELEASE,
	           (UINT16)code, 0);
}

/* 服务端是否接受 Unicode 键盘事件（连接后才有意义）。 */
JNI(jboolean, nativeUnicodeSupported)(JNIEnv* env, jclass cls, jlong handle)
{
	(void)env;
	(void)cls;
	rdpContext* context = (rdpContext*)(intptr_t)handle;
	return freerdp_settings_get_bool(context->settings, FreeRDP_UnicodeInput) ? JNI_TRUE : JNI_FALSE;
}

JNI(void, nativeClipboard)(JNIEnv* env, jclass cls, jlong handle, jstring text)
{
	(void)cls;
	wpContext* ctx = (wpContext*)(intptr_t)handle;
	const char* c = text ? (*env)->GetStringUTFChars(env, text, NULL) : NULL;
	pthread_mutex_lock(&ctx->lock);
	free(ctx->localText);
	ctx->localText = c ? _strdup(c) : NULL;
	pthread_mutex_unlock(&ctx->lock);
	if (c)
		(*env)->ReleaseStringUTFChars(env, text, c);
	push_event(ctx, EV_CLIPBOARD, 0, 0, 0);
}

/* 把帧缓冲的一块拷进 Android 位图。只应在 onUpdate / onConnected / onResize 回调里（会话线程上）调用。 */
JNI(jboolean, nativeCopy)(JNIEnv* env, jclass cls, jlong handle, jobject bitmap, jint x, jint y,
                          jint w, jint h)
{
	(void)cls;
	rdpContext* context = (rdpContext*)(intptr_t)handle;
	rdpGdi* gdi = context->gdi;
	if (!gdi || !gdi->primary_buffer)
		return JNI_FALSE;
	AndroidBitmapInfo info;
	if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS)
		return JNI_FALSE;
	if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width != gdi->width ||
	    info.height != gdi->height)
		return JNI_FALSE;
	if (x < 0) { w += x; x = 0; }
	if (y < 0) { h += y; y = 0; }
	if (x + w > (jint)info.width) w = (jint)info.width - x;
	if (y + h > (jint)info.height) h = (jint)info.height - y;
	if (w <= 0 || h <= 0)
		return JNI_TRUE;
	void* pixels;
	if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
		return JNI_FALSE;
	const UINT32 bpp = 4;
	for (jint row = 0; row < h; row++)
	{
		const BYTE* src = gdi->primary_buffer + (size_t)(y + row) * gdi->stride + (size_t)x * bpp;
		BYTE* dst = (BYTE*)pixels + (size_t)(y + row) * info.stride + (size_t)x * bpp;
		memcpy(dst, src, (size_t)w * bpp);
		/* 服务端给的 alpha 不可靠（常为 0），这里统一置为不透明 */
		for (jint i = 0; i < w; i++)
			dst[i * 4 + 3] = 0xFF;
	}
	AndroidBitmap_unlockPixels(env, bitmap);
	return JNI_TRUE;
}
