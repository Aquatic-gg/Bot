package gg.aquatic.bot.persistence

import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.launcher.TestExecutionListener
import org.junit.platform.launcher.TestIdentifier

/** Registered through ServiceLoader: closes the pools [PostgresTestDatabase] started once the test that used them ends. */
class PostgresTestDatabaseCleanup : TestExecutionListener {
    override fun executionFinished(testIdentifier: TestIdentifier, testExecutionResult: TestExecutionResult) {
        if (testIdentifier.isTest) PostgresTestDatabase.closeStarted()
    }
}
