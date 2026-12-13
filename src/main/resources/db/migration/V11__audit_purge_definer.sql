-- With a separate app role the purge is the only way rows leave audit_log: it runs with its owner's rights, so the
-- app role needs EXECUTE on it but no DELETE on the table. search_path is pinned so the body cannot be redirected.
ALTER FUNCTION audit_log_purge(integer) SECURITY DEFINER SET search_path = public, pg_temp;
