ALTER TABLE public.certificate_issue
    ADD COLUMN IF NOT EXISTS award_name_en VARCHAR(200),
    ADD COLUMN IF NOT EXISTS custom_fields TEXT;
