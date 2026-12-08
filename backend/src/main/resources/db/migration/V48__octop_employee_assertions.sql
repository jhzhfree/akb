CREATE TABLE t_octop_employee_assertion (
    instance_id VARCHAR(128) NOT NULL,
    jti CHAR(32) NOT NULL,
    expires_at BIGINT NOT NULL,
    PRIMARY KEY (instance_id, jti),
    INDEX idx_octop_employee_expiry (expires_at)
);
