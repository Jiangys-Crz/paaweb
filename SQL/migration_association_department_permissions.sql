CREATE TABLE IF NOT EXISTS public.association_department_permission (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    term VARCHAR(50),
    permissions TEXT NOT NULL DEFAULT '{}'
);

INSERT INTO public.association_department_permission (id) VALUES (1) ON CONFLICT (id) DO NOTHING;

CREATE INDEX IF NOT EXISTS idx_association_member_term_user ON public.association_member (term, user_id);
