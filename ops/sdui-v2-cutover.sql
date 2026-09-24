-- SDUI v2 无兼容切换：删除已经退出代码模型的旧表。
--
-- 适用条件：已部署仅含 /ws/sdui/v2 与环节模型的应用版本，且不再需要读取旧节点图、
-- 旧模板或旧命令历史。本脚本不可逆；执行前必须完成数据库备份。
--
-- PostgreSQL 15+。按依赖从子表到父表删除，全部在一个事务内执行。

BEGIN;

DROP TABLE IF EXISTS sdui_node_workflow_run_step;
DROP TABLE IF EXISTS sdui_node_workflow_run;
DROP TABLE IF EXISTS sdui_node_workflow_deployment;
DROP TABLE IF EXISTS sdui_node_workflow_definition;
DROP TABLE IF EXISTS sdui_workflow_ui_context;
DROP TABLE IF EXISTS sdui_device_primary_ui;
DROP TABLE IF EXISTS sdui_ui_template;
DROP TABLE IF EXISTS sdui_device_command;

COMMIT;
