import apiClient from '../../../services/api/apiClient.js';
import { ENDPOINTS } from '../../../services/api/endpoints.js';
import { config } from '../../../app/config.js';
import { buildMetadataPayload, isAdminProduct, isAdminProductPage, isMaterialList, isMeshStructureResponse, isMeshConfigurationResponse, isAdminProductPrintAssetList, validateThreeMfFile } from './adminProductContract.js';

const meshResourceLabels = {
  structure: 'cấu trúc mesh',
  configuration: 'cấu hình mesh đã lưu',
  materials: 'danh mục vật liệu và màu',
  preview: 'GLB riêng tư',
};

export function getAdminMeshLoadErrorMessage(resource, error) {
  const label = meshResourceLabels[resource] || 'dữ liệu chỉnh sửa sản phẩm';
  const status = error?.response?.status;
  if (status === 401) return `Phiên đăng nhập không còn quyền tải ${label}. Hãy đăng nhập lại.`;
  if (status === 403) return `Tài khoản hiện tại không có quyền tải ${label}.`;
  if (status === 404) return `Không tìm thấy ${label} cho sản phẩm này.`;
  if (status === 409) return resource === 'configuration'
    ? 'Cấu hình mesh đã thay đổi trên Backend (409). Tải lại revision trước khi chỉnh sửa hoặc lưu.'
    : `Dữ liệu ${label} đã thay đổi trên Backend (409). Tải lại trước khi tiếp tục.`;
  if (['ERR_NETWORK', 'ECONNABORTED', 'ETIMEDOUT', 'ECONNRESET'].includes(error?.code)) {
    return `Lỗi mạng khi tải ${label}. Kiểm tra kết nối rồi thử tải lại.`;
  }
  if (!error?.response && /không đúng hợp đồng/i.test(error?.message || '')) {
    return `Backend trả về dữ liệu ${label} không đúng hợp đồng. Hãy tải lại; nếu lỗi còn, cần kiểm tra phiên bản API.`;
  }
  if (!error?.response && error?.message) return `Lỗi khi tải ${label}: ${error.message}`;
  if (error?.response) return `Backend không thể tải ${label} (HTTP ${status || 'không xác định'}). Hãy thử lại.`;
  return `Không tải được ${label}. Hãy thử tải lại.`;
}

function requireProduct(value) {
  if (!isAdminProduct(value)) throw new Error('Backend trả về dữ liệu sản phẩm không đúng hợp đồng.');
  return value;
}

export async function listAdminProducts({ page = 0, size = 20, q = '', status = '' } = {}, { signal } = {}) {
  const result = await apiClient.get(ENDPOINTS.ADMIN_PRODUCTS.LIST, {
    params: { page, size, ...(q ? { q } : {}), ...(status ? { status } : {}) }, signal,
  });
  if (!isAdminProductPage(result)) throw new Error('Backend trả về danh sách sản phẩm không đúng hợp đồng.');
  return result;
}

export async function getAdminProduct(id, { signal } = {}) {
  return requireProduct(await apiClient.get(ENDPOINTS.ADMIN_PRODUCTS.DETAIL(id), { signal }));
}

export function createAdminProductImageApi(client = apiClient) {
  return {
    async getAdminProductImage(imagePath, { signal } = {}) {
      const match = /^\/api\/admin\/products\/media\/images\/([1-9]\d*)$/.exec(imagePath || '');
      if (!match) throw new Error('Backend trả về đường dẫn ảnh Admin không hợp lệ.');
      const image = await client.get(`/admin/products/media/images/${match[1]}`, { responseType: 'blob', signal });
      if (!(image instanceof Blob) || !['image/jpeg', 'image/png', 'image/webp'].includes(image.type.toLowerCase())) {
        throw new Error('Backend trả về Content-Type ảnh không hợp lệ.');
      }
      return image;
    },
  };
}

const productImageApi = createAdminProductImageApi();
export const getAdminProductImage = (...args) => productImageApi.getAdminProductImage(...args);

export function createAdminProductMediaApi(client = apiClient) {
  return {
    async getAdminProductPreviewMedia(id) {
      const productId = Number(id);
      if (!Number.isSafeInteger(productId) || productId < 1) throw new Error('Backend yêu cầu product id hợp lệ.');
      const apiBase = config.apiBaseUrl.replace(/\/+$/, '');
      return { productId, model3dUrl: `${apiBase}${ENDPOINTS.ADMIN_PRODUCTS.MODEL_PREVIEW(productId)}` };
    },
  };
}

const productMediaApi = createAdminProductMediaApi();
export const getAdminProductPreviewMedia = (...args) => productMediaApi.getAdminProductPreviewMedia(...args);

export async function createAdminProductDraft(values, images, model, client = apiClient) {
  const body = new FormData();
  body.append('data', new Blob([JSON.stringify(buildMetadataPayload(values))], { type: 'application/json' }));
  images.forEach(image => body.append('images', image, image.name));
  body.append('model', model, model.name);
  return requireProduct(await client.post(ENDPOINTS.ADMIN_PRODUCTS.LIST, body, {
    headers: { 'Content-Type': undefined },
    // 207 s cold start + nine serial 60 s Cloudinary requests = 747 s before
    // multipart transfer, validation, snapshot parsing, and database persistence.
    // At 5 Mbps, a 135 MiB request takes about 227 s; 20 min leaves roughly
    // 226 s for parsing and persistence after those measured/bounded costs.
    // Keep this longer timeout scoped to product creation only.
    timeout: 1_200_000,
  }));
}

export async function updateAdminProduct(id, values) {
  const result = await apiClient.patch(ENDPOINTS.ADMIN_PRODUCTS.DETAIL(id), buildMetadataPayload(values));
  return requireProduct(result);
}

export const publishAdminProduct = id => apiClient.post(ENDPOINTS.ADMIN_PRODUCTS.PUBLISH(id));
export const archiveAdminProduct = id => apiClient.post(ENDPOINTS.ADMIN_PRODUCTS.ARCHIVE(id));

export async function listAdminMaterials({ signal, client = apiClient } = {}) {
  const result = await client.get(ENDPOINTS.ADMIN_MATERIALS.LIST, { signal });
  if (!isMaterialList(result)) throw new Error('Backend trả về danh sách vật liệu không đúng hợp đồng.');
  return result;
}

export function createAdminProductMeshApi(client = apiClient) {
  return {
    async getStructure(productId, { signal } = {}) {
      const result = await client.get(ENDPOINTS.ADMIN_PRODUCTS.MESH_STRUCTURE(productId), { signal });
      if (!isMeshStructureResponse(result, Number(productId))) throw new Error('Backend trả về cấu trúc mesh không đúng hợp đồng.');
      return result;
    },
    async getConfiguration(productId, structure, { signal } = {}) {
      const result = await client.get(ENDPOINTS.ADMIN_PRODUCTS.MESH_CONFIGURATIONS(productId), { signal });
      if (!isMeshConfigurationResponse(result, structure)) throw new Error('Backend trả về cấu hình mesh không đúng hợp đồng.');
      return result;
    },
    async loadEditorResources(productId, { signal } = {}) {
      let structure;
      try {
        structure = await this.getStructure(productId, { signal });
      } catch (error) {
        return {
          structure: { status: 'error', error },
          configuration: { status: 'blocked' },
          materials: { status: 'blocked' },
        };
      }
      const [configuration, materials] = await Promise.allSettled([
        this.getConfiguration(productId, structure, { signal }),
        listAdminMaterials({ signal, client }),
      ]);
      return {
        structure: { status: 'ready', value: structure },
        configuration: configuration.status === 'fulfilled'
          ? { status: 'ready', value: configuration.value }
          : { status: 'error', error: configuration.reason },
        materials: materials.status === 'fulfilled'
          ? { status: 'ready', value: materials.value }
          : { status: 'error', error: materials.reason },
      };
    },
    async putConfiguration(productId, payload, structure, { signal } = {}) {
      const result = await client.put(ENDPOINTS.ADMIN_PRODUCTS.MESH_CONFIGURATIONS(productId), payload, { signal });
      if (!isMeshConfigurationResponse(result, structure)) throw new Error('Backend trả về kết quả lưu cấu hình mesh không đúng hợp đồng.');
      return result;
    },
  };
}

const meshApi = createAdminProductMeshApi();
export const getAdminProductMeshStructure = (...args) => meshApi.getStructure(...args);
export const getAdminProductMeshConfiguration = (...args) => meshApi.getConfiguration(...args);
export const getAdminProductMeshResources = (...args) => meshApi.loadEditorResources(...args);
export const putAdminProductMeshConfiguration = (...args) => meshApi.putConfiguration(...args);

export function createAdminProductPrintAssetApi(client = apiClient) {
  return {
    async upload(productId, file) {
      const validationError = validateThreeMfFile(file);
      if (validationError) throw new Error(validationError);
      const body = new FormData();
      body.append('file', file, file.name);
      const result = await client.post(ENDPOINTS.ADMIN_PRODUCTS.PRINT_ASSETS(productId), body, { headers: { 'Content-Type': undefined } });
      if (!isAdminProductPrintAssetList([result])) throw new Error('Backend trả về metadata tệp 3MF không đúng hợp đồng.');
      return result;
    },
    async list(productId, { signal } = {}) {
      const result = await client.get(ENDPOINTS.ADMIN_PRODUCTS.PRINT_ASSETS(productId), { signal });
      if (!isAdminProductPrintAssetList(result)) throw new Error('Backend trả về lịch sử tệp 3MF không đúng hợp đồng.');
      return result;
    },
  };
}

const printAssetApi = createAdminProductPrintAssetApi();
export const uploadAdminProductPrintAsset = (...args) => printAssetApi.upload(...args);
export const listAdminProductPrintAssets = (...args) => printAssetApi.list(...args);
