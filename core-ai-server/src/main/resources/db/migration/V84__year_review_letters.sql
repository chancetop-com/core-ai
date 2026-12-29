-- The personal letter of a year in review: one sentence about the year and one wish for the next, written once per
-- person and year. The numbers of a review are never stored; they are counted from the person's own chats on each visit,
-- so a deleted chat disappears from the review as well. status, claim_token, attempts and basis (a hash of the facts about
-- the year) belong to the latest attempt to write; "letter" is the last one that was finished and says itself what it was
-- written from.
CREATE TABLE IF NOT EXISTS app.year_review_letters
(
    user_id        TEXT        NOT NULL,
    review_year    INTEGER     NOT NULL,
    status         TEXT        NOT NULL CHECK (status IN ('WRITING', 'READY', 'FAILED')),
    claim_token    TEXT        NOT NULL,
    claimed_at     TIMESTAMPTZ NOT NULL,
    attempts       INTEGER     NOT NULL,
    prompt_version INTEGER     NOT NULL,
    basis          TEXT        NOT NULL,
    letter         JSONB,
    error          TEXT,
    completed_at   TIMESTAMPTZ,
    PRIMARY KEY (user_id, review_year)
);
