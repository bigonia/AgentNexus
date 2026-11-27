ALTER TABLE sdui_business_deployment
    ADD COLUMN deployment_serial bigint;

WITH numbered AS (
    SELECT id,
           row_number() OVER (
               PARTITION BY user_id, business_id
               ORDER BY deployed_at NULLS LAST, id
           ) AS serial
    FROM sdui_business_deployment
)
UPDATE sdui_business_deployment deployment
SET deployment_serial = numbered.serial
FROM numbered
WHERE deployment.id = numbered.id;

CREATE TABLE sdui_business_deployment_counter (
    user_id varchar(255) NOT NULL,
    business_id varchar(64) NOT NULL,
    next_serial bigint NOT NULL,
    PRIMARY KEY (user_id, business_id)
);

INSERT INTO sdui_business_deployment_counter (user_id, business_id, next_serial)
SELECT user_id, business_id, max(deployment_serial) + 1
FROM sdui_business_deployment
GROUP BY user_id, business_id;

ALTER TABLE sdui_business_deployment
    ALTER COLUMN deployment_serial SET NOT NULL;

CREATE UNIQUE INDEX uq_sdui_business_deployment_serial
    ON sdui_business_deployment (user_id, business_id, deployment_serial);
