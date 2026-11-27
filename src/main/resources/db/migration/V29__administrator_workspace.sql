ALTER TABLE platform_user ADD COLUMN administrator boolean NOT NULL DEFAULT false;
INSERT INTO platform_user(id,name,administrator) VALUES ('admin','管理员工作区',true)
ON CONFLICT(id) DO UPDATE SET administrator=true;
