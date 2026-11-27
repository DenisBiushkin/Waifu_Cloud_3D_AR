CREATE TABLE figures (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    original_key TEXT NOT NULL,
    model_key TEXT,
    model_content_type TEXT,
    mock BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_figures_user FOREIGN KEY (user_id) REFERENCES app_users (id)
);

CREATE TABLE generation_jobs (
    id UUID PRIMARY KEY,
    figure_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempt INT NOT NULL DEFAULT 0,
    max_attempts INT NOT NULL DEFAULT 3,
    lease_token UUID,
    lease_expires_at TIMESTAMP WITH TIME ZONE,
    heartbeat_at TIMESTAMP WITH TIME ZONE,
    error_message TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_generation_jobs_figure FOREIGN KEY (figure_id) REFERENCES figures (id)
);

CREATE INDEX idx_generation_jobs_status_created ON generation_jobs (status, created_at);
CREATE INDEX idx_generation_jobs_figure ON generation_jobs (figure_id);

CREATE TABLE share_links (
    id UUID PRIMARY KEY,
    figure_id UUID NOT NULL,
    token VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_share_links_figure FOREIGN KEY (figure_id) REFERENCES figures (id),
    CONSTRAINT uq_share_links_token UNIQUE (token)
);
