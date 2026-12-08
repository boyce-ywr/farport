package com.ywr.farport.ui

import android.net.Uri

/** 一棵用户授权过的目录树（SAF）。文件页的位置标签栏里，排在「本机」后面。 */
class GrantedTree(val uri: Uri, val label: String)
