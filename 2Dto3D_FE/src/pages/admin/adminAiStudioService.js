import apiClient from '../../services/api/apiClient';

const PROVIDERS = '/admin/ai-studio/providers';
const JOBS = '/admin/ai-studio/jobs';

const cleanParams = params => Object.fromEntries(
  Object.entries(params || {}).filter(([, value]) => value !== '' && value !== null && value !== undefined),
);

export const listAiStudioProviders = ({ signal } = {}) =>
  apiClient.get(PROVIDERS, { signal });

export const updateAiStudioProvider = (providerKey, payload) =>
  apiClient.put(`${PROVIDERS}/${encodeURIComponent(providerKey)}`, payload);

export const listAiStudioJobs = (params, { signal } = {}) =>
  apiClient.get(JOBS, { params: cleanParams(params), signal });

export const cancelAiStudioJob = jobId =>
  apiClient.post(`${JOBS}/${encodeURIComponent(jobId)}/cancel`);

export function getAdminAiStudioErrorMessage(error) {
  const status = error?.response?.status;
  if (status === 401) return 'Phiên đăng nhập không còn hợp lệ. Hãy đăng nhập lại.';
  if (status === 403) return 'Tài khoản hiện tại không có quyền quản lý AI Studio.';
  if (status === 404) return 'Không tìm thấy job hoặc trạng thái provider.';
  if (status === 409) return 'Dữ liệu đã thay đổi. Đã tải lại trạng thái mới nhất.';
  return 'Không thể đọc hoặc cập nhật dữ liệu AI Studio. Hãy thử tải lại.';
}
