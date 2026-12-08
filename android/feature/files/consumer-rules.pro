# pdfbox-android：BouncyCastle 被有意排除（只用于证书加密 / 数字签名，见 THIRD_PARTY.md）。
# 遇到证书加密的 PDF 时 pdfbox 会抛错，预览器捕获后降级为「只渲染、没有文本层」。
-dontwarn org.bouncycastle.**
