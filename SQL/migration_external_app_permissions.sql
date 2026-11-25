-- 部署后端前执行。已有密钥默认不授予权限，需在后台明确授权。
-- 可重复执行，不会覆盖已经设置的权限。
ALTER TABLE public.external_app
    ADD COLUMN IF NOT EXISTS external_login_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS external_board_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS cp_tracker_read_enabled BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN public.external_app.external_login_enabled IS '是否允许调用外部登录及登录验证码接口';
COMMENT ON COLUMN public.external_app.external_board_enabled IS '是否允许向外榜上传题目及提交记录';
COMMENT ON COLUMN public.external_app.cp_tracker_read_enabled IS '是否允许读取 CP Tracker 数据';
