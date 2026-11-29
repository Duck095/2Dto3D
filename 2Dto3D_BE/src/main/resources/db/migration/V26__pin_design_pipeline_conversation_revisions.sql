-- V25 snapshots the original project prompt and ordered inputs as revision 1.
-- Existing jobs used that original project data even if the conversation was subsequently edited.
ALTER TABLE public.design_reference_set_versions ADD COLUMN conversation_revision_id uuid;
ALTER TABLE public.design_pipeline_jobs
    ADD COLUMN conversation_revision_id uuid,
    DROP CONSTRAINT ck_design_job_target;

UPDATE public.design_reference_set_versions v
SET conversation_revision_id = r.revision_id
FROM public.design_conversation_revisions r
WHERE r.project_id = v.project_id AND r.owner_user_id = v.owner_user_id AND r.revision_no = 1;

UPDATE public.design_pipeline_jobs j
SET reference_version_id = m.reference_version_id
FROM public.design_model_versions m
WHERE j.stage = 'MODEL_MESH' AND m.model_version_id = j.model_version_id;

UPDATE public.design_pipeline_jobs j
SET conversation_revision_id = v.conversation_revision_id
FROM public.design_reference_set_versions v
WHERE v.reference_version_id = j.reference_version_id;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.design_reference_set_versions WHERE conversation_revision_id IS NULL)
       OR EXISTS (SELECT 1 FROM public.design_pipeline_jobs WHERE conversation_revision_id IS NULL) THEN
        RAISE EXCEPTION 'Pipeline backfill requires the original V25 conversation snapshot for every existing job and reference version';
    END IF;
END $$;

ALTER TABLE public.design_reference_set_versions
    ALTER COLUMN conversation_revision_id SET NOT NULL,
    ADD CONSTRAINT fk_design_reference_conversation_revision
        FOREIGN KEY (project_id, owner_user_id, conversation_revision_id)
        REFERENCES public.design_conversation_revisions (project_id, owner_user_id, revision_id),
    ADD CONSTRAINT uq_design_reference_conversation_revision
        UNIQUE (reference_version_id, project_id, owner_user_id, conversation_revision_id);

ALTER TABLE public.design_model_versions
    ADD CONSTRAINT uq_design_model_reference_version UNIQUE (model_version_id, reference_version_id);

ALTER TABLE public.design_pipeline_jobs
    ALTER COLUMN conversation_revision_id SET NOT NULL,
    ALTER COLUMN reference_version_id SET NOT NULL,
    ADD CONSTRAINT ck_design_job_target CHECK (
        (stage = 'REFERENCE_IMAGE' AND model_version_id IS NULL)
        OR (stage = 'MODEL_MESH' AND model_version_id IS NOT NULL)
    ),
    ADD CONSTRAINT fk_design_job_reference_revision
        FOREIGN KEY (reference_version_id, project_id, owner_user_id, conversation_revision_id)
        REFERENCES public.design_reference_set_versions (reference_version_id, project_id, owner_user_id, conversation_revision_id),
    ADD CONSTRAINT fk_design_job_model_reference
        FOREIGN KEY (model_version_id, reference_version_id)
        REFERENCES public.design_model_versions (model_version_id, reference_version_id);

-- Every worker claim, including a lease retry, increments attempt_count before provider work.
-- Older binaries omit the transaction-local marker and cannot commit that claim.
CREATE FUNCTION public.require_revision_aware_design_pipeline_claim()
RETURNS trigger LANGUAGE plpgsql SET search_path = pg_catalog AS $$
BEGIN
    IF current_setting('app.design_pipeline_revision_worker', true) IS DISTINCT FROM 'on' THEN
        RAISE EXCEPTION USING ERRCODE = '23514',
            CONSTRAINT = 'design_pipeline_current_worker',
            MESSAGE = 'design_pipeline_current_worker: claim requires a revision-aware worker';
    END IF;
    RETURN NEW;
END;
$$;

REVOKE ALL ON FUNCTION public.require_revision_aware_design_pipeline_claim() FROM PUBLIC;

CREATE TRIGGER require_revision_aware_design_pipeline_claim
    BEFORE UPDATE OF attempt_count ON public.design_pipeline_jobs
    FOR EACH ROW EXECUTE FUNCTION public.require_revision_aware_design_pipeline_claim();
