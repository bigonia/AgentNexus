CREATE TABLE sdui_workflow_processor_revision (
    user_id varchar(64) NOT NULL,
    processor_id varchar(64) NOT NULL,
    revision integer NOT NULL,
    name varchar(120) NOT NULL,
    input_schema jsonb NOT NULL,
    output_schema jsonb NOT NULL,
    retry_safe boolean NOT NULL,
    PRIMARY KEY(user_id,processor_id,revision),
    FOREIGN KEY(user_id,processor_id) REFERENCES sdui_workflow_processor(user_id,id)
);
INSERT INTO sdui_workflow_processor_revision(user_id,processor_id,revision,name,input_schema,output_schema,retry_safe)
SELECT user_id,id,revision,name,input_schema,output_schema,retry_safe FROM sdui_workflow_processor;
