-- ============================================================
-- 外部证书信息查询 API 权限迁移
--
-- 1. 为 API Key（external_app）增加“证书信息读取”权限。
-- 2. 已有密钥默认不授予该权限，必须在后台“API Key 授权管理”中显式勾选。
-- 3. 脚本幂等，可重复执行；不会覆盖任何已设置的权限。
--
-- 部署顺序：先执行本迁移，再发布后端；否则后端查询新列会失败。
-- ============================================================
BEGIN;

ALTER TABLE public.external_app
    ADD COLUMN IF NOT EXISTS certificate_read_enabled BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN public.external_app.certificate_read_enabled
    IS '是否允许调用外部证书信息查询接口（按学校+学号查询、预览和下载证书）';

COMMIT;
