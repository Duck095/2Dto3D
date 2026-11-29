import { useCallback, useEffect, useMemo, useState } from 'react';
import Button from '../../components/ui/Button';
import StatusBadge from '../../components/admin/StatusBadge';
import {
  cancelAiStudioJob,
  getAdminAiStudioErrorMessage,
  listAiStudioJobs,
  listAiStudioProviders,
  updateAiStudioProvider,
} from './adminAiStudioService';
import './admin-ai-studio.css';

const PAGE_SIZE = 25;
const PROVIDER_LABELS = { GPT_IMAGE: 'GPT Image', MESHY: 'Meshy' };
const OPERATION_LABELS = {
  MODEL_MESH: 'Tạo model',
  ANALYZE_PRINTABILITY: 'Kiểm tra khả năng in sơ bộ',
  RETEXTURE: 'Phối màu',
  SPLIT: 'Tách model',
  REPAIR: 'Sửa lỗi in sơ bộ',
};
const STATUS_TONES = { COMPLETED: 'success', FAILED: 'danger', PROCESSING: 'info', PENDING: 'warning', CANCELLED: 'neutral' };

function formatDate(value) {
  if (!value) return '—';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? '—' : new Intl.DateTimeFormat('vi-VN', { dateStyle: 'medium', timeStyle: 'short' }).format(date);
}

function providerIsActive(provider) {
  return Boolean(provider?.dispatchEnabled && !provider?.emergencyStopped);
}

export default function AdminAiStudioPage() {
  const [providers, setProviders] = useState({ items: [], loading: true, error: null });
  const [jobs, setJobs] = useState({ items: [], page: 0, totalPages: 0, totalElements: 0, loading: true, error: null });
  const [filters, setFilters] = useState({ operationType: '', status: '' });
  const [page, setPage] = useState(0);
  const [reload, setReload] = useState(0);
  const [mutationKey, setMutationKey] = useState('');
  const [notice, setNotice] = useState('');

  const refresh = useCallback(() => setReload(value => value + 1), []);
  const params = useMemo(() => ({ ...filters, page, size: PAGE_SIZE }), [filters, page]);

  useEffect(() => {
    const controller = new AbortController();
    setProviders(current => ({ ...current, loading: true, error: null }));
    listAiStudioProviders({ signal: controller.signal })
      .then(items => {
        if (!controller.signal.aborted) setProviders({ items: Array.isArray(items) ? items : [], loading: false, error: null });
      })
      .catch(error => {
        if (!controller.signal.aborted) setProviders(current => ({ ...current, loading: false, error: getAdminAiStudioErrorMessage(error) }));
      });
    return () => controller.abort();
  }, [reload]);

  useEffect(() => {
    const controller = new AbortController();
    setJobs(current => ({ ...current, loading: true, error: null }));
    listAiStudioJobs(params, { signal: controller.signal })
      .then(result => {
        if (!controller.signal.aborted) setJobs({
          items: Array.isArray(result?.content) ? result.content : [],
          page: Number.isInteger(result?.page) ? result.page : page,
          totalPages: Number.isInteger(result?.totalPages) ? result.totalPages : 0,
          totalElements: Number.isInteger(result?.totalElements) ? result.totalElements : 0,
          loading: false,
          error: null,
        });
      })
      .catch(error => {
        if (!controller.signal.aborted) setJobs(current => ({ ...current, loading: false, error: getAdminAiStudioErrorMessage(error) }));
      });
    return () => controller.abort();
  }, [params, page, reload]);

  const changeFilter = (name, value) => {
    setFilters(current => ({ ...current, [name]: value }));
    setPage(0);
  };

  const handleProviderChange = async (provider, nextActive) => {
    const label = PROVIDER_LABELS[provider.providerKey] || provider.providerKey;
    if (nextActive && !window.confirm(`Bật ${label}? Các job đang chờ đủ điều kiện có thể được gửi tới provider.`)) return;
    setMutationKey(provider.providerKey);
    setNotice('');
    try {
      await updateAiStudioProvider(provider.providerKey, {
        dispatchEnabled: nextActive,
        emergencyStopped: !nextActive,
        expectedVersion: provider.version,
      });
      setNotice(`Đã cập nhật trạng thái ${label}.`);
      refresh();
    } catch (error) {
      setNotice(getAdminAiStudioErrorMessage(error));
      refresh();
    } finally {
      setMutationKey('');
    }
  };

  const handleCancel = async job => {
    if (job.status !== 'PENDING' || !window.confirm('Hủy job đang chờ này?')) return;
    setMutationKey(job.operationId);
    setNotice('');
    try {
      await cancelAiStudioJob(job.operationId);
      setNotice('Đã gửi yêu cầu hủy job đang chờ.');
      refresh();
    } catch (error) {
      setNotice(getAdminAiStudioErrorMessage(error));
      refresh();
    } finally {
      setMutationKey('');
    }
  };

  return <div className="admin-ai-studio">
    <header className="admin-ai-studio__header">
      <div><p className="admin-ai-studio__eyebrow">AI &amp; 3D</p><h1>AI Management</h1><p>Trạng thái provider V28 và lịch sử các job AI Studio.</p></div>
      <Button variant="outline" onClick={refresh} disabled={providers.loading || jobs.loading}>Tải lại</Button>
    </header>

    {notice && <p className="admin-ai-studio__notice" role="status">{notice}</p>}

    <section className="admin-ai-studio__section" aria-labelledby="admin-ai-providers-title">
      <div className="admin-ai-studio__section-heading"><div><h2 id="admin-ai-providers-title">Trạng thái provider V28</h2><p>Emergency stop luôn chặn dispatch. Bật provider có thể gửi các job đủ điều kiện đang chờ.</p></div></div>
      {providers.error && <p className="admin-ai-studio__error" role="alert">{providers.error}</p>}
      {providers.loading && <p role="status">Đang tải trạng thái provider…</p>}
      {!providers.loading && !providers.error && providers.items.length === 0 && <p>Backend chưa trả trạng thái provider.</p>}
      <div className="admin-ai-studio__provider-grid">{providers.items.map(provider => {
        const active = providerIsActive(provider);
        const providerKey = provider.providerKey;
        return <article className="admin-ai-studio__provider" key={providerKey}>
          <div className="admin-ai-studio__provider-heading"><h3>{PROVIDER_LABELS[providerKey] || providerKey}</h3><StatusBadge tone={active ? 'success' : provider.emergencyStopped ? 'danger' : 'warning'}>{active ? 'Đang bật' : provider.emergencyStopped ? 'Emergency stop' : 'Đang tắt'}</StatusBadge></div>
          <dl><div><dt>Dispatch</dt><dd>{provider.dispatchEnabled ? 'Cho phép' : 'Tắt'}</dd></div><div><dt>Emergency stop</dt><dd>{provider.emergencyStopped ? 'Bật' : 'Tắt'}</dd></div><div><dt>Cập nhật</dt><dd>{formatDate(provider.updatedAt)}</dd></div><div><dt>Version</dt><dd>{provider.version}</dd></div></dl>
          <div className="admin-ai-studio__provider-actions">
            {active
              ? <Button variant="outline" disabled={mutationKey === providerKey} onClick={() => handleProviderChange(provider, false)}>Tắt và emergency stop</Button>
              : <Button disabled={mutationKey === providerKey} onClick={() => handleProviderChange(provider, true)}>Bật provider</Button>}
          </div>
        </article>;
      })}</div>
    </section>

    <section className="admin-ai-studio__section" aria-labelledby="admin-ai-jobs-title">
      <div className="admin-ai-studio__section-heading"><div><h2 id="admin-ai-jobs-title">AI Studio jobs</h2><p>{jobs.totalElements} job · hiển thị task reference, owner/project lineage và đối soát credits.</p></div></div>
      <div className="admin-ai-studio__filters">
        <label>Operation<select value={filters.operationType} onChange={event => changeFilter('operationType', event.target.value)}><option value="">Tất cả operation</option><option value="MODEL_MESH">Tạo model</option><option value="ANALYZE_PRINTABILITY">Analyze Printability</option><option value="RETEXTURE">Retexture</option><option value="SPLIT">Auto Split</option><option value="REPAIR">Repair</option></select></label>
        <label>Trạng thái<select value={filters.status} onChange={event => changeFilter('status', event.target.value)}><option value="">Tất cả trạng thái</option><option value="PENDING">PENDING</option><option value="PROCESSING">PROCESSING</option><option value="COMPLETED">COMPLETED</option><option value="FAILED">FAILED</option><option value="CANCELLED">CANCELLED</option></select></label>
      </div>
      {jobs.error && <p className="admin-ai-studio__error" role="alert">{jobs.error}</p>}
      {jobs.loading && <p role="status">Đang tải jobs…</p>}
      {!jobs.loading && !jobs.error && <div className="admin-ai-studio__table-wrap"><table><thead><tr><th>Operation / trạng thái</th><th>Owner / project</th><th>Model lineage</th><th>Provider task</th><th>Credits / reservation</th><th>Cập nhật / lỗi</th><th>Thao tác</th></tr></thead><tbody>
        {jobs.items.map(job => <tr key={job.operationId}>
          <td><strong>{OPERATION_LABELS[job.operationType] || job.operationType}</strong><small>{job.operationId}</small><StatusBadge tone={STATUS_TONES[job.status] || 'neutral'}>{job.status}</StatusBadge></td>
          <td><span>Owner ID {job.ownerUserId}</span><small>{job.projectId}</small></td>
          <td><small>Nguồn: {job.sourceModelVersionId || '—'}</small><small>Đầu ra: {job.outputModelVersionId || '—'}</small></td>
          <td><code>{job.providerTaskReference || '—'}</code></td>
          <td><small>Reserved: {job.creditsReserved ?? '—'}</small><small>Consumed: {job.creditsConsumed ?? '—'}</small><StatusBadge tone={job.reservationStatus === 'SETTLED' ? 'success' : job.reservationStatus === 'UNKNOWN' ? 'danger' : 'neutral'}>{job.reservationStatus || 'No reservation'}</StatusBadge></td>
          <td><small>{formatDate(job.updatedAt)}</small>{job.safeErrorCode && <small className="admin-ai-studio__error-code">{job.safeErrorCode}</small>}</td>
          <td>{job.status === 'PENDING' && <Button variant="outline" disabled={mutationKey === job.operationId} onClick={() => handleCancel(job)}>Hủy job</Button>}</td>
        </tr>)}
        {jobs.items.length === 0 && <tr><td colSpan="7">Không có job phù hợp bộ lọc.</td></tr>}
      </tbody></table></div>}
      <div className="admin-ai-studio__pagination"><span>Trang {jobs.totalPages ? page + 1 : 0} / {jobs.totalPages}</span><div><Button variant="outline" disabled={page <= 0 || jobs.loading} onClick={() => setPage(value => Math.max(0, value - 1))}>Trước</Button><Button variant="outline" disabled={page + 1 >= jobs.totalPages || jobs.loading} onClick={() => setPage(value => value + 1)}>Sau</Button></div></div>
    </section>
  </div>;
}
