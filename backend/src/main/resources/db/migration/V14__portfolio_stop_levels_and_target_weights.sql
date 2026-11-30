CREATE TABLE portfolio_stop_levels (
    portfolio_id BIGINT NOT NULL,
    symbol VARCHAR(32) NOT NULL,
    stop_loss NUMERIC(19,6),
    take_profit NUMERIC(19,6),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_portfolio_stop_levels PRIMARY KEY (portfolio_id, symbol),
    CONSTRAINT fk_portfolio_stop_levels_portfolio FOREIGN KEY (portfolio_id) REFERENCES portfolios(id) ON DELETE CASCADE,
    CONSTRAINT ck_portfolio_stop_levels_positive CHECK ((stop_loss IS NULL OR stop_loss > 0) AND (take_profit IS NULL OR take_profit > 0)),
    CONSTRAINT ck_portfolio_stop_levels_any CHECK (stop_loss IS NOT NULL OR take_profit IS NOT NULL)
);

CREATE TABLE portfolio_target_weights (
    portfolio_id BIGINT NOT NULL,
    target_key VARCHAR(32) NOT NULL,
    weight NUMERIC(9,6) NOT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_portfolio_target_weights PRIMARY KEY (portfolio_id, target_key),
    CONSTRAINT fk_portfolio_target_weights_portfolio FOREIGN KEY (portfolio_id) REFERENCES portfolios(id) ON DELETE CASCADE,
    CONSTRAINT ck_portfolio_target_weights_range CHECK (weight >= 0 AND weight <= 1)
);
