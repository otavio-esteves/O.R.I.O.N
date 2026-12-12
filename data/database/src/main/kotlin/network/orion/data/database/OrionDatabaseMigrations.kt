package network.orion.data.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object OrionDatabaseMigrations {
    val ALL: Array<Migration> get() = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15)

    val MIGRATION_14_15: Migration = object : Migration(14, 15) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE INDEX index_orion_tasks_createdAt_taskId ON orion_tasks (createdAt DESC, taskId ASC)")
            db.execSQL("CREATE INDEX index_orion_reminders_createdAt_reminderId ON orion_reminders (createdAt DESC, reminderId ASC)")
            db.execSQL("CREATE INDEX index_orion_timers_createdAt_timerId ON orion_timers (createdAt DESC, timerId ASC)")
            db.execSQL("CREATE INDEX index_orion_memories_createdAt_memoryId ON orion_memories (createdAt DESC, memoryId ASC)")
        }
    }

    val MIGRATION_13_14: Migration = object : Migration(13, 14) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS orion_transcript_history_control (
                id INTEGER NOT NULL PRIMARY KEY, enabledSince INTEGER, revision INTEGER NOT NULL,
                allocatedBytes INTEGER NOT NULL)""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS orion_transcript_history (
                transcriptId TEXT NOT NULL PRIMARY KEY, capturedAt INTEGER NOT NULL, source TEXT NOT NULL,
                contentEnvelope BLOB NOT NULL, chargeBytes INTEGER NOT NULL, pending INTEGER NOT NULL,
                consentRevision INTEGER NOT NULL)""")
            db.execSQL("""CREATE INDEX IF NOT EXISTS index_orion_transcript_history_pending_capturedAt_transcriptId
                ON orion_transcript_history (pending, capturedAt, transcriptId)""")
        }
    }

    val MIGRATION_12_13: Migration = object : Migration(12, 13) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE orion_sentinel_consent ADD COLUMN personalizationSince INTEGER")
        }
    }

    val MIGRATION_11_12: Migration = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
            enableOrionSecureDelete(db)
            db.execSQL("DROP TRIGGER IF EXISTS orion_remove_ineligible_memory_postings")
            db.execSQL("DROP TABLE orion_memory_fts")
            createMemoryFts(db)
            db.execSQL("DELETE FROM orion_memory_index_state")
            db.execSQL(ORION_SCRUB_INELIGIBLE_MEMORY_POSTINGS)
        }
    }

    val MIGRATION_10_11: Migration = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE orion_sentinel_consent ADD COLUMN evaluationFloor INTEGER NOT NULL DEFAULT 0")
            // Previous saves never asked for indexing consent. Keep their encrypted records.
            db.query("PRAGMA secure_delete=ON").use {
                check(it.moveToFirst() && it.getInt(0) == 1)
            }
            db.execSQL("DROP TRIGGER IF EXISTS orion_remove_ineligible_memory_postings")
            db.execSQL("DROP TABLE orion_memory_fts")
            db.execSQL("""UPDATE orion_memories SET sensitivity = 'SENSITIVE'
                WHERE origin = 'USER_DECLARED' AND sensitivity = 'PERSONAL'""")
            createMemoryFts(db)
            db.execSQL("DELETE FROM orion_memory_index_state")
            db.execSQL(ORION_REMOVE_INELIGIBLE_MEMORY_POSTINGS)
        }
    }

    val MIGRATION_9_10: Migration = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE INDEX IF NOT EXISTS index_orion_tasks_status_createdAt ON orion_tasks (status, createdAt)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS orion_sentinel_consent (
                id INTEGER NOT NULL PRIMARY KEY, enabled INTEGER NOT NULL, version INTEGER NOT NULL)""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS orion_sentinel_suggestions (
                suggestionId TEXT NOT NULL PRIMARY KEY, taskId TEXT NOT NULL, reservedAt INTEGER NOT NULL)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_orion_sentinel_suggestions_reservedAt ON orion_sentinel_suggestions (reservedAt)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_orion_sentinel_suggestions_taskId ON orion_sentinel_suggestions (taskId)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS orion_sentinel_feedback (
                suggestionId TEXT NOT NULL, kind TEXT NOT NULL, occurredAt INTEGER NOT NULL, timeToActionMillis INTEGER,
                PRIMARY KEY(suggestionId, kind), FOREIGN KEY(suggestionId) REFERENCES orion_sentinel_suggestions(suggestionId)
                ON UPDATE NO ACTION ON DELETE CASCADE)""")
        }
    }

    val MIGRATION_8_9: Migration = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            createMemoryFts(db)
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_memory_index_state` (
                `id` INTEGER NOT NULL, `cursor` TEXT NOT NULL, `ready` INTEGER NOT NULL, PRIMARY KEY(`id`))""")
            db.execSQL(ORION_REMOVE_INELIGIBLE_MEMORY_POSTINGS)
        }
    }

    private fun createMemoryFts(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE VIRTUAL TABLE IF NOT EXISTS `orion_memory_fts` USING FTS4(
            `memoryId` TEXT NOT NULL, `body` TEXT NOT NULL, tokenize=unicode61, notindexed=`memoryId`)""")
    }

    val MIGRATION_7_8: Migration = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE orion_memories ADD COLUMN type TEXT")
            db.execSQL("ALTER TABLE orion_memories ADD COLUMN importance REAL")
            db.execSQL("ALTER TABLE orion_memories ADD COLUMN validFrom INTEGER")
            db.execSQL("ALTER TABLE orion_memories ADD COLUMN validUntil INTEGER")
            db.execSQL("ALTER TABLE orion_memories ADD COLUMN expiresAt INTEGER")
            db.execSQL("ALTER TABLE orion_memories ADD COLUMN detailsEnvelope BLOB")
            db.execSQL("ALTER TABLE orion_memories ADD COLUMN lastAccessedAt INTEGER")
            db.execSQL("ALTER TABLE orion_memories ADD COLUMN accessCount INTEGER NOT NULL DEFAULT 0")
        }
    }

    val MIGRATION_6_7: Migration = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE orion_memories ADD COLUMN originEventId TEXT")
        }
    }

    val MIGRATION_5_6: Migration = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS orion_model_registry (
                modelId TEXT NOT NULL, displayName TEXT NOT NULL, filePath TEXT NOT NULL,
                sha256 TEXT NOT NULL, sizeBytes INTEGER NOT NULL, architecture TEXT, quantization TEXT,
                contextLimit INTEGER, status TEXT NOT NULL, createdAt INTEGER NOT NULL,
                lastValidatedAt INTEGER, version INTEGER NOT NULL, PRIMARY KEY(modelId))""")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_orion_model_registry_filePath ON orion_model_registry(filePath)")
        }
    }

    val MIGRATION_4_5: Migration = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Historical reminders preserve their logical state and never acquire delivery consent.
            db.execSQL("ALTER TABLE orion_reminders ADD COLUMN localDateTime TEXT")
            db.execSQL("ALTER TABLE orion_reminders ADD COLUMN recurrenceRule TEXT")
            db.execSQL("ALTER TABLE orion_reminders ADD COLUMN resolutionDecision TEXT")
            db.execSQL("ALTER TABLE orion_reminders ADD COLUMN resolvedOffsetSeconds INTEGER")
            db.execSQL("ALTER TABLE orion_reminders ADD COLUMN scheduleMethod TEXT NOT NULL DEFAULT 'UNSCHEDULED'")
            db.execSQL("ALTER TABLE orion_reminders ADD COLUMN requestCode INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE orion_reminders ADD COLUMN fireGeneration INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE orion_reminders ADD COLUMN lastScheduledAt INTEGER")
            db.execSQL("ALTER TABLE orion_reminders ADD COLUMN lastScheduledGeneration INTEGER")
            db.execSQL("ALTER TABLE orion_reminders ADD COLUMN registrationConfirmed INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE orion_reminders ADD COLUMN lastFiredAt INTEGER")
            db.execSQL("ALTER TABLE orion_reminders ADD COLUMN deliveryActionId TEXT")
            db.execSQL("""CREATE TABLE IF NOT EXISTS orion_reminder_series (
                reminderId TEXT NOT NULL, seriesId TEXT NOT NULL, ruleCanonical TEXT NOT NULL,
                occurrenceCount INTEGER NOT NULL, currentIndex INTEGER NOT NULL, state TEXT NOT NULL,
                createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, version INTEGER NOT NULL,
                PRIMARY KEY(reminderId), FOREIGN KEY(reminderId) REFERENCES orion_reminders(reminderId)
                ON UPDATE NO ACTION ON DELETE CASCADE)""")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_orion_reminder_series_seriesId ON orion_reminder_series(seriesId)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS orion_reminder_occurrences (
                reminderId TEXT NOT NULL, occurrenceIndex INTEGER NOT NULL, seriesId TEXT NOT NULL,
                actionId TEXT NOT NULL, generation INTEGER NOT NULL, scheduledAt INTEGER NOT NULL,
                requestedLocalDateTime TEXT NOT NULL, resolvedLocalDateTime TEXT NOT NULL, offsetSeconds INTEGER NOT NULL,
                resolutionDecision TEXT NOT NULL, PRIMARY KEY(reminderId, occurrenceIndex),
                FOREIGN KEY(seriesId) REFERENCES orion_reminder_series(seriesId) ON UPDATE NO ACTION ON DELETE CASCADE)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_orion_reminder_occurrences_seriesId ON orion_reminder_occurrences(seriesId)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_orion_reminder_occurrences_actionId ON orion_reminder_occurrences(actionId)")
        }
    }

    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_timers` (
                `timerId` TEXT NOT NULL, `contentEnvelope` BLOB NOT NULL, `sensitivity` TEXT NOT NULL,
                `durationMillis` INTEGER NOT NULL, `startedWallAt` INTEGER NOT NULL, `deadlineWallAt` INTEGER NOT NULL,
                `bootSessionId` INTEGER NOT NULL, `startedElapsedRealtime` INTEGER NOT NULL,
                `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `status` TEXT NOT NULL,
                `version` INTEGER NOT NULL, PRIMARY KEY(`timerId`))""".trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_orion_timers_status_updatedAt` ON `orion_timers` (`status`, `updatedAt`)")
        }
    }

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_tasks` (
                `taskId` TEXT NOT NULL, `contentEnvelope` BLOB NOT NULL, `sensitivity` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `status` TEXT NOT NULL,
                `version` INTEGER NOT NULL, PRIMARY KEY(`taskId`))""".trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_orion_tasks_status_updatedAt` ON `orion_tasks` (`status`, `updatedAt`)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_reminders` (
                `reminderId` TEXT NOT NULL, `contentEnvelope` BLOB NOT NULL, `sensitivity` TEXT NOT NULL,
                `scheduledAt` INTEGER NOT NULL, `zoneId` TEXT NOT NULL, `createdAt` INTEGER NOT NULL,
                `updatedAt` INTEGER NOT NULL, `status` TEXT NOT NULL, `precision` TEXT NOT NULL,
                `version` INTEGER NOT NULL, PRIMARY KEY(`reminderId`))""".trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_orion_reminders_status_scheduledAt` ON `orion_reminders` (`status`, `scheduledAt`)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_memories` (
                `memoryId` TEXT NOT NULL, `contentEnvelope` BLOB NOT NULL, `sensitivity` TEXT NOT NULL,
                `origin` TEXT NOT NULL, `confidence` REAL NOT NULL, `userConfirmed` INTEGER NOT NULL,
                `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `status` TEXT NOT NULL,
                `supersedesId` TEXT, `version` INTEGER NOT NULL, PRIMARY KEY(`memoryId`))""".trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_orion_memories_status_updatedAt` ON `orion_memories` (`status`, `updatedAt`)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_memory_claims` (
                `claimId` TEXT NOT NULL, `memoryId` TEXT NOT NULL, `statementEnvelope` BLOB NOT NULL,
                `sensitivity` TEXT NOT NULL, `origin` TEXT NOT NULL, `confidence` REAL NOT NULL,
                `userConfirmed` INTEGER NOT NULL, `status` TEXT NOT NULL, `validFrom` INTEGER NOT NULL,
                `validUntil` INTEGER, `version` INTEGER NOT NULL, PRIMARY KEY(`claimId`),
                FOREIGN KEY(`memoryId`) REFERENCES `orion_memories`(`memoryId`) ON UPDATE NO ACTION ON DELETE CASCADE)""".trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_orion_memory_claims_memoryId` ON `orion_memory_claims` (`memoryId`)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_audit` (
                `auditId` TEXT NOT NULL, `aggregateId` TEXT NOT NULL, `aggregateVersion` INTEGER NOT NULL,
                `eventCode` TEXT NOT NULL, `occurredAt` INTEGER NOT NULL, `correlationId` TEXT NOT NULL,
                `preserveUntilReview` INTEGER NOT NULL, PRIMARY KEY(`auditId`))""".trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_orion_audit_occurredAt` ON `orion_audit` (`occurredAt`)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_technical_events` (
                `technicalEventId` TEXT NOT NULL, `component` TEXT NOT NULL, `eventCode` TEXT NOT NULL,
                `occurredAt` INTEGER NOT NULL, `correlationId` TEXT NOT NULL, PRIMARY KEY(`technicalEventId`))""".trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_orion_technical_events_occurredAt` ON `orion_technical_events` (`occurredAt`)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_domain_event_outbox` (
                `eventId` TEXT NOT NULL, `aggregateId` TEXT NOT NULL, `aggregateVersion` INTEGER NOT NULL,
                `eventType` TEXT NOT NULL, `schemaVersion` INTEGER NOT NULL, `payloadSensitivity` TEXT NOT NULL,
                `occurredAt` INTEGER NOT NULL, `correlationId` TEXT NOT NULL, `status` TEXT NOT NULL,
                `attemptCount` INTEGER NOT NULL, `nextAttemptAt` INTEGER NOT NULL, `deliveredAt` INTEGER,
                `version` INTEGER NOT NULL, PRIMARY KEY(`eventId`))""".trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_orion_domain_event_outbox_status_nextAttemptAt` ON `orion_domain_event_outbox` (`status`, `nextAttemptAt`)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_event_consumer_receipts` (
                `eventId` TEXT NOT NULL, `consumerId` TEXT NOT NULL, `consumedAt` INTEGER NOT NULL,
                PRIMARY KEY(`eventId`, `consumerId`),
                FOREIGN KEY(`eventId`) REFERENCES `orion_domain_event_outbox`(`eventId`) ON UPDATE NO ACTION ON DELETE CASCADE)""".trimIndent())
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_ingress_envelopes` (
                `ingressId` TEXT NOT NULL, `idempotencyScope` TEXT NOT NULL, `idempotencyKey` TEXT NOT NULL,
                `canonicalPayloadHash` TEXT NOT NULL, `schemaVersion` INTEGER NOT NULL, `commandType` TEXT NOT NULL,
                `source` TEXT NOT NULL, `priority` INTEGER NOT NULL, `correlationId` TEXT NOT NULL,
                `payloadSensitivity` TEXT NOT NULL, `payloadEnvelope` BLOB NOT NULL,
                `receivedAt` INTEGER NOT NULL, `expiresAt` INTEGER NOT NULL, `idempotencyRetainUntil` INTEGER NOT NULL,
                `status` TEXT NOT NULL, `version` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL,
                `attemptCount` INTEGER NOT NULL, `lastErrorCode` TEXT, PRIMARY KEY(`ingressId`))""".trimIndent())
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_orion_ingress_envelopes_idempotencyScope_idempotencyKey` ON `orion_ingress_envelopes` (`idempotencyScope`, `idempotencyKey`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_orion_ingress_envelopes_status_receivedAt` ON `orion_ingress_envelopes` (`status`, `receivedAt`)")
        }
    }

    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_action_requests` (
                `actionId` TEXT NOT NULL, `skill` TEXT NOT NULL, `argumentSchemaVersion` INTEGER NOT NULL,
                `argumentsEnvelope` BLOB NOT NULL, `targetEnvelope` BLOB NOT NULL, `payloadSensitivity` TEXT NOT NULL,
                `authorizationLevel` TEXT NOT NULL, `sideEffectClass` TEXT NOT NULL, `recoveryStrategy` TEXT NOT NULL,
                `idempotencyMode` TEXT NOT NULL, `policyVersion` TEXT NOT NULL, `status` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `idempotencyScope` TEXT NOT NULL,
                `idempotencyKey` TEXT NOT NULL, `idempotencyKeyIssuer` TEXT NOT NULL,
                `canonicalPayloadSchemaVersion` INTEGER NOT NULL, `idempotencyRetainUntil` INTEGER NOT NULL,
                `correlationId` TEXT NOT NULL, `requiresConfirmation` INTEGER NOT NULL,
                `normalizedPayloadHash` TEXT NOT NULL, `confirmationFingerprint` TEXT NOT NULL,
                `version` INTEGER NOT NULL, `attemptCount` INTEGER NOT NULL, `lastError` TEXT,
                `confirmedAt` INTEGER, `confirmationExpiresAt` INTEGER, `confirmedPayloadHash` TEXT,
                `policyVersionAtConfirmation` TEXT, `payloadLockedAt` INTEGER, `executionStartedAt` INTEGER,
                `executedAt` INTEGER, `executionToken` TEXT, `executionId` TEXT, `claimedBy` TEXT,
                `leaseBootSessionId` INTEGER, `leaseStartedElapsedRealtime` INTEGER,
                `leaseExpiresElapsedRealtime` INTEGER, `leaseWallStartedAt` INTEGER,
                PRIMARY KEY(`actionId`))""".trimIndent())
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_orion_action_requests_idempotencyScope_idempotencyKey` ON `orion_action_requests` (`idempotencyScope`, `idempotencyKey`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_orion_action_requests_status_updatedAt` ON `orion_action_requests` (`status`, `updatedAt`)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS `orion_action_audit` (
                `auditId` TEXT NOT NULL, `actionId` TEXT NOT NULL, `actionVersion` INTEGER NOT NULL,
                `fromStatus` TEXT, `toStatus` TEXT NOT NULL, `occurredAt` INTEGER NOT NULL,
                `correlationId` TEXT NOT NULL, PRIMARY KEY(`auditId`),
                FOREIGN KEY(`actionId`) REFERENCES `orion_action_requests`(`actionId`) ON UPDATE NO ACTION ON DELETE RESTRICT)""".trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_orion_action_audit_actionId` ON `orion_action_audit` (`actionId`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_orion_action_audit_actionId_actionVersion` ON `orion_action_audit` (`actionId`, `actionVersion`)")
        }
    }
}

internal fun enableOrionSecureDelete(db: SupportSQLiteDatabase) {
    db.query("PRAGMA secure_delete=ON").use {
        check(it.moveToFirst() && it.getInt(0) == 1)
    }
}
