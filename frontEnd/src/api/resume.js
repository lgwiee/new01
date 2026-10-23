import request from './request'

export const uploadResume = (formData) =>
  request.post('/resume/upload', formData, {
    headers: { 'Content-Type': 'multipart/form-data' }
  })
export const parseResume = (id) => request.post(`/resume/${id}/parse`)
export const getResumeList = () => request.get('/resume/list')
export const getResumeDetail = (id) => request.get(`/resume/${id}`)
/**
 * 修改简历基础信息（T105 起后端真的有这个端点了：PUT /api/resume/{resumeId}）。
 *
 * <p>历史备注：这个函数在 T105 之前是**死接口** —— 后端只能上传/删除，没有 PUT。
 * 现在它被 {@code ResumeUpload.vue} 的「手动填写」使用，用于给"未识别"的简历
 * 补上姓名/联系方式等基础字段。
 */
export const updateResume = (id, data) => request.put(`/resume/${id}`, data)
export const deleteResume = (id) => request.delete(`/resume/${id}`)
