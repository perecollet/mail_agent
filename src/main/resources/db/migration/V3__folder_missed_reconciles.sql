-- =====================================================================
-- V3 · Folders that disappear from the server (design §5.4)
-- =====================================================================

-- Consecutive daily reconciliations in which a stored folder was absent from the
-- server's folder listing. Reset to 0 whenever the folder is seen again. After
-- three misses in a row, its live emails are marked deleted.
ALTER TABLE mail_folder
    ADD COLUMN missed_reconciles integer NOT NULL DEFAULT 0 CHECK (missed_reconciles >= 0);
