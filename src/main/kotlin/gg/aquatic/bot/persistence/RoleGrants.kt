package gg.aquatic.bot.persistence

import gg.aquatic.bot.config.EnvConfig
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction

/**
 * Two-role mode: the migration role owns the schema, the app role gets data access only. [apply] runs as the owner
 * after every migration, so tables added by a later migration are covered without default privileges. [verify] runs as
 * the app role and refuses a start whose role could still alter the audit triggers. Messages name variables, never values.
 */
internal object RoleGrants {
    // exposed-shift's default history and lock tables; the app role has no business with them.
    private val HISTORY_TABLES = listOf("schema_history", "schema_history_lock")
    private const val AUDIT_TABLE = "audit_log"
    private const val PURGE_FUNCTION = "audit_log_purge(integer)"

    /** Quotes [name] as a SQL identifier; the quote is doubled so no input can end the identifier. */
    fun quote(name: String): String = "\"" + name.replace("\"", "\"\"") + "\""

    /** The statements [apply] runs, in order; separate from the execution so the text can be checked without a database. */
    fun grantStatements(schema: String, appRole: String): List<String> {
        require(EnvConfig.ROLE_NAME.matches(appRole)) { "${EnvConfig.DATABASE_USER} is not a plain role name" }
        val inSchema = quote(schema)
        val role = quote(appRole)
        val audit = "$inSchema.${quote(AUDIT_TABLE)}"
        return buildList {
            add("GRANT USAGE ON SCHEMA $inSchema TO $role")
            add("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA $inSchema TO $role")
            add("GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA $inSchema TO $role")
            add("REVOKE TRUNCATE, REFERENCES, TRIGGER ON ALL TABLES IN SCHEMA $inSchema FROM $role")
            add("REVOKE UPDATE, DELETE ON $audit FROM $role")
            // The lock table exists only while a migration runs, so the revoke is conditional on the table being there.
            for (table in HISTORY_TABLES) {
                val qualified = "$inSchema.${quote(table)}"
                add("DO \$\$ BEGIN IF to_regclass('${qualified.replace("'", "''")}') IS NOT NULL THEN REVOKE ALL ON $qualified FROM $role; END IF; END \$\$")
            }
            add("REVOKE ALL ON FUNCTION $inSchema.$PURGE_FUNCTION FROM PUBLIC")
            add("GRANT EXECUTE ON FUNCTION $inSchema.$PURGE_FUNCTION TO $role")
        }
    }

    /** Runs as the owner. Idempotent: every statement can be repeated with the same result. */
    fun apply(tx: JdbcTransaction, appRole: String) {
        require(EnvConfig.ROLE_NAME.matches(appRole)) { "${EnvConfig.DATABASE_USER} is not a plain role name" }
        val exists = tx.exec("SELECT 1 FROM pg_roles WHERE rolname = ?", listOf(TextColumnType() to appRole)) { it.next() } == true
        check(exists) { "The role named by ${EnvConfig.DATABASE_USER} does not exist; create it first (see the README, Database roles)" }
        val schema = tx.currentSchema()
        for (statement in grantStatements(schema, appRole)) tx.exec(statement)
    }

    /** Runs as the app role; throws [IllegalStateException] with the variables to fix when the role is not restricted. */
    fun verify(tx: JdbcTransaction) {
        val schema = tx.currentSchema()
        val literal = "'" + schema.replace("'", "''") + "'"
        val superuser = tx.exec("SELECT rolsuper FROM pg_roles WHERE rolname = current_user") {
            it.next() && it.getBoolean(1)
        } == true
        check(!superuser) { "${EnvConfig.DATABASE_USER} must not be a superuser when ${EnvConfig.DATABASE_MIGRATION_USER} is set" }

        val owned = tx.exec("SELECT count(*) FROM pg_tables WHERE schemaname = $literal AND tableowner = current_user") {
            it.next() && it.getLong(1) > 0
        } == true
        check(!owned) { "${EnvConfig.DATABASE_USER} must not own tables; the owner is ${EnvConfig.DATABASE_MIGRATION_USER}" }

        val member = tx.exec(
            "SELECT pg_has_role(current_user, tableowner, 'MEMBER') FROM pg_tables " +
                "WHERE schemaname = $literal AND tablename = '$AUDIT_TABLE'",
        ) { it.next() && it.getBoolean(1) } == true
        check(!member) { "${EnvConfig.DATABASE_USER} must not be a member of the role behind ${EnvConfig.DATABASE_MIGRATION_USER}" }

        // From PG 15 the public schema belongs to pg_database_owner, whose only member is the database owner, so this
        // also refuses an app role that owns the database; a role in the owner's group is a member by inheritance.
        val schemaOwner = tx.exec("SELECT pg_has_role(current_user, nspowner, 'MEMBER') FROM pg_namespace WHERE nspname = $literal") {
            it.next() && it.getBoolean(1)
        } == true
        check(!schemaOwner) { "${EnvConfig.DATABASE_USER} must not own the schema or be a member of its owner; the owner is ${EnvConfig.DATABASE_MIGRATION_USER}" }

        val databaseOwner = tx.exec("SELECT pg_has_role(current_user, datdba, 'MEMBER') FROM pg_database WHERE datname = current_database()") {
            it.next() && it.getBoolean(1)
        } == true
        check(!databaseOwner) { "${EnvConfig.DATABASE_USER} must not own the database or be a member of its owner; the owner is ${EnvConfig.DATABASE_MIGRATION_USER}" }

        val canAppend = tx.exec("SELECT has_table_privilege(current_user, '${quote(schema).replace("'", "''")}.$AUDIT_TABLE', 'INSERT')") {
            it.next() && it.getBoolean(1)
        } == true
        check(canAppend) { "${EnvConfig.DATABASE_USER} cannot write ${AUDIT_TABLE}; grants were not applied" }
    }

    private fun JdbcTransaction.currentSchema(): String =
        checkNotNull(exec("SELECT current_schema()") { if (it.next()) it.getString(1) else null }) {
            "The connection has no current schema"
        }
}
