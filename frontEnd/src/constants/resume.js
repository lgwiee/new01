/**
 * 简历上传 / 解析相关的前端常量（T105）
 *
 * 口径来源：resume-service `ResumeErrorCodes.NOT_RECOGNIZED`、`ResumeService.ALLOWED_EXTENSIONS`
 * 与 `MAX_PARSE_BYTES`。**改一处必须同步另一处**，否则会出现
 * "后端判成非简历、前端还当正常简历"这种各说各话的状态。
 */

/** 后端 code（`ResumeController` 返回的 `errorCode` 字段） */
export const RESUME_NOT_RECOGNIZED = 'RESUME_NOT_RECOGNIZED'

/**
 * 上传前的前端白名单，与后端 `ResumeServiceImpl.ALLOWED_EXTENSIONS` 对齐
 * （pdf / doc / docx / txt / jpg / jpeg / png）。
 */
export const RESUME_ALLOWED_EXT = ['pdf', 'doc', 'docx', 'txt', 'jpg', 'jpeg', 'png']

/**
 * 上传前的体积上限（MB）。
 *
 * <p>注意与后端两道阈值的区别：
 * <ul>
 *   <li>后端 multipart 上限 50MB（Spring `max-file-size`）；</li>
 *   <li>后端**解析**上限 20MB（`MAX_PARSE_BYTES`，超过只存不解析）；</li>
 *   <li>这里 10MB 是**产品口径**：一份正常简历几百 KB，10MB 已经非常宽松，
 *       再大基本是扫描件拼贴或误选文件。</li>
 * </ul>
 * 想要放宽到 20MB（跟解析上限对齐）只改这一个数字即可。
 */
export const RESUME_MAX_UPLOAD_MB = 10

/** 后端 parse_status 取值 → 语义（0=解析中 1=成功 2=失败） */
export const RESUME_PARSE_STATUS = {
  PARSING: 0,
  OK: 1,
  FAILED: 2
}
