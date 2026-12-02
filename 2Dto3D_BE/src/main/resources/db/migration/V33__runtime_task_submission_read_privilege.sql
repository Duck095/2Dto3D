-- Task APIs read immutable submissions for the Admin acceptance queue and task details.
-- Keep the grant column-scoped so new submission fields do not become readable implicitly.
GRANT SELECT (
    id,
    task_id,
    submission_number,
    submitted_by_user_id,
    submitted_by_staff_profile_id,
    assignment_cycle,
    result_description,
    result_url,
    submitted_at
) ON TABLE public.task_submissions TO app_runtime;

DO $$
BEGIN
    IF NOT has_column_privilege('app_runtime', 'public.task_submissions', 'task_id', 'SELECT')
       OR NOT has_column_privilege('app_runtime', 'public.task_submissions', 'assignment_cycle', 'SELECT')
       OR NOT has_column_privilege('app_runtime', 'public.task_submissions', 'submitted_at', 'SELECT')
       OR has_table_privilege('app_runtime', 'public.task_submissions', 'INSERT')
       OR has_table_privilege('app_runtime', 'public.task_submissions', 'UPDATE')
       OR has_table_privilege('app_runtime', 'public.task_submissions', 'DELETE') THEN
        RAISE EXCEPTION 'V33 task submission read privilege contract is incomplete or grants mutation access'
            USING ERRCODE = '42501';
    END IF;
END;
$$;
