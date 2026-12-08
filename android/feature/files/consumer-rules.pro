# pdfbox-android：BouncyCastle 被有意排除（只用于证书加密 / 数字签名，见 THIRD_PARTY.md）。
# 遇到证书加密的 PDF 时 pdfbox 会抛错，预览器捕获后降级为「只渲染、没有文本层」。
-dontwarn org.bouncycastle.**
# JPEG 2000（JPXFilter）解码器是 pdfbox-android 的可选依赖，只在 pdfbox 自己渲染图片时用；
# 本应用渲染走 PdfRenderer，pdfbox 只取文本与目录，不引入它。
-dontwarn com.gemalto.jp2.**
