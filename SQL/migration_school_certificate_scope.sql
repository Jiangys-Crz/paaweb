ALTER TABLE public.university
    ADD COLUMN IF NOT EXISTS certificate_scope_name VARCHAR(100);

-- School admins can update the display name. Certificate lookup uses a name registered
-- independently of that display field so a rename cannot expand access.
UPDATE public.university current_school
SET certificate_scope_name = BTRIM(current_school.university_name)
WHERE current_school.certificate_scope_name IS NULL
  AND NULLIF(BTRIM(current_school.university_name), '') IS NOT NULL
  AND NOT EXISTS (
      SELECT 1 FROM public.university other_school
      WHERE other_school.university_id <> current_school.university_id
        AND (BTRIM(other_school.university_name) = BTRIM(current_school.university_name)
          OR other_school.certificate_scope_name = BTRIM(current_school.university_name))
  );

CREATE UNIQUE INDEX IF NOT EXISTS idx_university_certificate_scope_name
    ON public.university (certificate_scope_name)
    WHERE certificate_scope_name IS NOT NULL;

CREATE OR REPLACE FUNCTION public.capture_university_certificate_scope()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    NEW.certificate_scope_name := NULLIF(BTRIM(NEW.university_name), '');
    IF EXISTS (
        SELECT 1 FROM public.university
        WHERE certificate_scope_name = NEW.certificate_scope_name
    ) THEN
        NEW.certificate_scope_name := NULL;
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_capture_university_certificate_scope ON public.university;
CREATE TRIGGER trg_capture_university_certificate_scope
    BEFORE INSERT ON public.university
    FOR EACH ROW EXECUTE FUNCTION public.capture_university_certificate_scope();
