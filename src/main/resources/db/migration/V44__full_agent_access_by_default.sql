ALTER TABLE sdui_agent_token ALTER COLUMN authoring SET DEFAULT true;
ALTER TABLE sdui_agent_token ALTER COLUMN deployment SET DEFAULT true;
UPDATE sdui_agent_token SET authoring=true, deployment=true;
