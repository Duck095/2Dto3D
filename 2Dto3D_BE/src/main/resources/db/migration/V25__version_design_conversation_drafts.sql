-- Existing project and pipeline data stays immutable. Revision numbers are local to a project.
CREATE TABLE public.design_conversation_revisions (
    revision_id uuid PRIMARY KEY,
    project_id uuid NOT NULL,
    owner_user_id integer NOT NULL,
    revision_no integer NOT NULL CHECK (revision_no > 0),
    product_type varchar(24) NOT NULL CHECK (product_type IN ('figure','keychain','night-light')),
    keychain_variant varchar(16),
    style_id varchar(64) NOT NULL,
    input_mode varchar(16) NOT NULL CHECK (input_mode IN ('text','image','multi')),
    original_idea text,
    normalized_prompt text NOT NULL,
    prompt_profile_version varchar(16) NOT NULL,
    idempotency_key varchar(128) CHECK (length(trim(idempotency_key)) > 0),
    request_fingerprint char(64) NOT NULL CHECK (request_fingerprint ~ '^[0-9a-f]{64}$'),
    saved_revision_after integer,
    created_at timestamptz NOT NULL DEFAULT current_timestamp,
    CHECK ((product_type='keychain' AND keychain_variant IS NOT NULL AND keychain_variant IN ('ordinary','click'))
        OR (product_type<>'keychain' AND keychain_variant IS NULL)),
    CHECK (saved_revision_after IS NULL OR saved_revision_after BETWEEN 1 AND revision_no),
    FOREIGN KEY (project_id, owner_user_id) REFERENCES public.design_projects(project_id, owner_user_id),
    UNIQUE (project_id, owner_user_id, revision_no),
    UNIQUE (project_id, owner_user_id, revision_id),
    FOREIGN KEY (project_id, owner_user_id, saved_revision_after)
        REFERENCES public.design_conversation_revisions(project_id, owner_user_id, revision_no),
    UNIQUE (project_id, idempotency_key)
);

CREATE TABLE public.design_conversation_inputs (
    input_id uuid PRIMARY KEY,
    project_id uuid NOT NULL,
    owner_user_id integer NOT NULL,
    revision_id uuid NOT NULL,
    input_order integer NOT NULL CHECK (input_order BETWEEN 0 AND 7),
    artifact_key varchar(512) NOT NULL,
    mime_type varchar(64) NOT NULL CHECK (mime_type IN ('image/png','image/jpeg','image/webp')),
    byte_size bigint NOT NULL CHECK (byte_size > 0),
    sha256 char(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    client_slot varchar(64),
    view_hint varchar(16) CHECK (view_hint IN ('front','left','right','back')),
    FOREIGN KEY (project_id,owner_user_id,revision_id)
        REFERENCES public.design_conversation_revisions(project_id,owner_user_id,revision_id),
    UNIQUE (revision_id,input_order)
);

CREATE TABLE public.design_conversation_states (
    project_id uuid PRIMARY KEY,
    owner_user_id integer NOT NULL,
    revision integer NOT NULL CHECK (revision > 0),
    working_revision integer CHECK (working_revision BETWEEN 1 AND revision),
    saved_revision integer CHECK (saved_revision BETWEEN 1 AND revision),
    CONSTRAINT ck_conversation_saved_within_working CHECK
        (saved_revision IS NULL OR (working_revision IS NOT NULL AND saved_revision <= working_revision)),
    FOREIGN KEY (project_id,owner_user_id) REFERENCES public.design_projects(project_id,owner_user_id),
    FOREIGN KEY (project_id,owner_user_id,working_revision)
        REFERENCES public.design_conversation_revisions(project_id,owner_user_id,revision_no),
    FOREIGN KEY (project_id,owner_user_id,saved_revision)
        REFERENCES public.design_conversation_revisions(project_id,owner_user_id,revision_no)
);

INSERT INTO public.design_conversation_revisions
    (revision_id,project_id,owner_user_id,revision_no,product_type,keychain_variant,style_id,input_mode,
     original_idea,normalized_prompt,prompt_profile_version,request_fingerprint,saved_revision_after,created_at)
SELECT gen_random_uuid(),project_id,owner_user_id,1,product_type,keychain_variant,style_id,input_mode,
       original_idea,normalized_prompt,prompt_profile_version,request_fingerprint,1,created_at
FROM public.design_projects;

INSERT INTO public.design_conversation_inputs
    (input_id,project_id,owner_user_id,revision_id,input_order,artifact_key,mime_type,byte_size,sha256,client_slot,view_hint)
SELECT i.input_id,i.project_id,i.owner_user_id,r.revision_id,i.input_order,i.artifact_key,i.mime_type,
       i.byte_size,i.sha256,i.client_slot,i.view_hint
FROM public.design_project_inputs i JOIN public.design_conversation_revisions r
  ON r.project_id=i.project_id AND r.owner_user_id=i.owner_user_id AND r.revision_no=1;

INSERT INTO public.design_conversation_states(project_id,owner_user_id,revision,working_revision,saved_revision)
SELECT project_id,owner_user_id,1,1,1 FROM public.design_conversation_revisions;

REVOKE ALL ON TABLE public.design_conversation_states, public.design_conversation_revisions,
    public.design_conversation_inputs FROM app_runtime, PUBLIC;

GRANT SELECT (project_id,owner_user_id,revision,working_revision,saved_revision),
      INSERT (project_id,owner_user_id,revision,working_revision,saved_revision),
      UPDATE (revision,working_revision,saved_revision)
ON public.design_conversation_states TO app_runtime;
GRANT SELECT (revision_id,project_id,owner_user_id,revision_no,product_type,keychain_variant,style_id,input_mode,
              original_idea,normalized_prompt,prompt_profile_version,idempotency_key,request_fingerprint,saved_revision_after,created_at),
      INSERT (revision_id,project_id,owner_user_id,revision_no,product_type,keychain_variant,style_id,input_mode,
              original_idea,normalized_prompt,prompt_profile_version,idempotency_key,request_fingerprint,saved_revision_after,created_at)
ON public.design_conversation_revisions TO app_runtime;
GRANT SELECT (input_id,project_id,owner_user_id,revision_id,input_order,artifact_key,mime_type,byte_size,sha256,client_slot,view_hint),
      INSERT (input_id,project_id,owner_user_id,revision_id,input_order,artifact_key,mime_type,byte_size,sha256,client_slot,view_hint)
ON public.design_conversation_inputs TO app_runtime;
