CREATE TABLE figure_photos (
    id UUID PRIMARY KEY,
    figure_id UUID NOT NULL,
    s3_key TEXT NOT NULL,
    ordinal INT NOT NULL,
    is_selected BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_figure_photos_figure FOREIGN KEY (figure_id) REFERENCES figures (id) ON DELETE CASCADE,
    CONSTRAINT uq_figure_photos_figure_ordinal UNIQUE (figure_id, ordinal)
);

CREATE INDEX idx_figure_photos_figure ON figure_photos (figure_id);
