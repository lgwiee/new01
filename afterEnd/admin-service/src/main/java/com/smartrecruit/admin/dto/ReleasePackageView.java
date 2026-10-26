package com.smartrecruit.admin.dto;

/**
 * dist 目录里一个发布包的只读视图（T128）。
 *
 * <p><b>为什么 version 从文件名取，而不是从包里读</b>：
 * 列表接口要展示 dist 里<b>所有</b>历史包（现在有 4 个 App + 3 个 Runtime），
 * 每个都打开 zip 读一遍 json 才能拿版本号，等于每次刷新列表把 1.5GB 包全解压一遍。
 * 文件名本身就是发布规范的一部分（{@code TSG-UserTool-App-<x.y.z>.zip}），
 * 上传时已经强制校验过文件名与包内版本一致，所以列表用文件名是安全的。
 * 真正写 version.json 时（{@code POST /manifest}）仍然以<b>包内</b> app-info / runtime.json 为准。
 *
 * <p><b>为什么 sha256 只给前 12 位</b>：这一列是给人眼比对用的（和 version.json 里
 * {@code appSha256} 的前 12 位对一下就知道清单指向的是不是这个包）。
 * 64 位全量塞进表格会把列宽撑爆，而且真要全量值应该去读 {@code .sha256} 文件。
 *
 * @param name         文件名（dist 下的名字，不含目录）
 * @param kind         {@code app} 或 {@code runtime}
 * @param version      从文件名解析出的 x.y.z
 * @param size         字节数
 * @param sizeText     人读的大小（"310.5 KB"）
 * @param lastModified 最后修改时间，ISO-8601 带时区
 * @param sha256Prefix sha256 前 12 位；算不出来时是 "-"
 * @param sha256Source {@code sidecar}（读 .sha256 文件）/ {@code computed}（现算）/ {@code unavailable}
 */
public record ReleasePackageView(
        String name,
        String kind,
        String version,
        long size,
        String sizeText,
        String lastModified,
        String sha256Prefix,
        String sha256Source) {
}
