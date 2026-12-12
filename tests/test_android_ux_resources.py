"""Static wiring contract for the first Material 3 knowledge workspace shell.

This does not stand in for a device accessibility, layout or lifecycle test.
"""
from __future__ import annotations

import unittest
import re
from pathlib import Path
from xml.etree import ElementTree as ET


ROOT = Path(__file__).resolve().parents[1] / "third_party/markor/app/src/main"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class KnowledgeWorkspaceShellTests(unittest.TestCase):
    def test_sqlite_warning_scopes_read_only_checks_without_repairing_vault(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        index = (folder / "KnowledgeLocalIndex.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        start = index.index('public static final class IndexHealth')
        end = index.index('private final File databaseFile;', start)
        diagnostic = index[start:end]
        self.assertIn('PRAGMA quick_check(1)', diagnostic)
        self.assertIn('PRAGMA quick_check(notes)', diagnostic)
        self.assertIn('PRAGMA quick_check(documents_fts)', diagnostic)
        self.assertIn('catch (SQLiteException unsupportedOrFailed)', diagnostic)
        self.assertNotIn('db.execSQL(', diagnostic)
        self.assertIn('"ok".equals(quickCheck) && isStructurallyHealthy()', diagnostic)
        health_method = index[index.index('public synchronized IndexHealth healthReport()'):
                              index.index('synchronized IndexHealth syntheticHealthOnReadWriteConnection()')]
        self.assertIn('SQLiteDatabase.OPEN_READONLY', health_method)
        self.assertNotIn('SQLiteDatabase.OPEN_READWRITE', health_method)
        self.assertIn('quickCheckNotesReadOnly=', qa)
        self.assertIn('quickCheckFtsReadOnly=', qa)
        self.assertIn('quickCheckNotesReadWrite=', qa)
        self.assertIn('quickCheckFtsReadWrite=', qa)
        self.assertIn('real index remains read-only and unmodified', qa)

    def test_hybrid_android_sqlite_qa_joins_both_indexes_and_filters_changed_bytes(self):
        qa = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDeviceQaRunner.java").read_text()
        start = qa.index("private String checkSyntheticHybridIndex()")
        end = qa.index("\n    private ", start + 1)
        fixture = qa[start:end]
        self.assertIn('step("HYBRID-INDEX-19", this::checkSyntheticHybridIndex)', qa)
        for marker in ("KnowledgeVaultScanner.scan(vault, 12,",
                       "KnowledgeEmbeddingChunks.fromNote(bodies[i])",
                       "testIndex.beginEmbedding(paths[i],",
                       "testIndex.appendEmbeddingBatch(paths[i],",
                       'testIndex.evidenceSearch("amber violet", 8)',
                       "testIndex.semanticSearch(model, query, 8)",
                       "KnowledgeHybridRanking.combine(",
                       "KnowledgeHybridRanking.selectBalancedIndices(",
                       "matchesIndexedEvidenceSource(",
                       'bodies[4].replace("violet", "VIOLET")',
                       "semanticP50us=", "semanticP95us=", "semanticTrials=21",
                       "hybridVerifiedRecallAt4=4/4", "artificialVectorsOnly=true"):
            self.assertIn(marker, fixture)
        self.assertIn("removeSandbox(sandbox)", fixture)
        self.assertNotIn("KnowledgeEmbeddingClient.embed", fixture)

    def test_embedding_multichunk_android_qa_requires_complete_sealed_best_chunk(self):
        qa = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDeviceQaRunner.java").read_text()
        start = qa.index("private String checkSyntheticMultichunkIndex()")
        end = qa.index("\n    private ", start + 1)
        fixture = qa[start:end]
        self.assertIn('step("EMBED-CHUNKS-19", this::checkSyntheticMultichunkIndex)', qa)
        for marker in ('chunks.size() != 2', 'testIndex.beginEmbedding("multi.md",',
                       'new float[][]{near}', 'new float[][]{exact}',
                       'testIndex.hasEmbeddings("multi.md",',
                       'testIndex.semanticSearch(model, exact, 8)',
                       'testIndex.syntheticSemanticSearchWithBudget(model, exact, 8, 1)',
                       'testIndex.syntheticSemanticSearchWithBudget(model, exact, 8, 2)',
                       'oneCandidateBudgetBounded=true',
                       'exactMatchAtTwoChunkBudget=true',
                       'EMBED_MULTICHUNK_BUDGET_MISMATCH',
                       'hits.get(0).excerptStart != chunks.get(1).start',
                       'testIndex.matchesIndexedEvidenceSource(',
                       'incompleteExcluded=true', 'bestLaterChunkSelected=true',
                       'perPathDeduplicated=true', 'removeSandbox(sandbox)'):
            self.assertIn(marker, fixture)
        self.assertNotIn('KnowledgeEmbeddingClient.embed', fixture)

    def test_local_e5_manual_cancel_checks_before_checkpoint_and_resume_is_device_tested(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        activity = (folder / "KnowledgeHubActivity.java").read_text()
        local_start = activity.index("private void startLocalEmbeddingBuild(")
        local_end = activity.index("\n    private void cancelEmbeddingBuild()", local_start)
        local = activity[local_start:local_end]
        tokenization = local[local.index('KnowledgeE5LocalChunks.fromNote('):
                             local.index('final int from = index.beginEmbedding(')]
        self.assertIn('throw new InterruptedIOException(', tokenization)
        self.assertIn('embeddingGeneration.get() != operation', tokenization)
        embed = local.index("vectors[j - position] = client.embed(tokens);")
        checkpoint = local.index("index.appendEmbeddingBatch(", embed)
        between = local[embed:checkpoint]
        self.assertIn("Thread.currentThread().isInterrupted()", between)
        self.assertIn("embeddingGeneration.get() != operation", between)
        self.assertIn("embeddingSourceUnchanged(note, sourceSha)", between)

        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn('step("EMBED-RESUME-M3", this::checkSyntheticEmbeddingResume)', qa)
        start = qa.index("private String checkSyntheticEmbeddingResume()")
        end = qa.index("\n    private ", start + 1)
        fixture = qa[start:end]
        for marker in ('qa-resume.sqlite', 'previewEmbeddingResumeOffset(',
                       'testIndex.beginEmbedding("resume.md",',
                       'testIndex.appendEmbeddingBatch("resume.md",',
                       'testIndex.semanticSearch(model, first, 8).isEmpty()',
                       'staleOffsetRejected', 'staleSourceRejected',
                       'sameSizeRevisionStartsAtZero=true',
                       'noModelCall=true', 'removeSandbox(sandbox)'):
            self.assertIn(marker, fixture)
        self.assertNotIn('KnowledgeE5LocalClient', fixture)
        self.assertNotIn('KnowledgeEmbeddingClient.embed', fixture)

    def test_semantic_cap_uses_fast_path_until_exact_lsh_priority_is_necessary(self):
        index = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeLocalIndex.java").read_text()
        for marker in ('SELECT COUNT(*) FROM embedding_chunks',
                       'c.getLong(0) > candidateBudget',
                       'KnowledgeEmbeddingLsh.BITS + 1',
                       'appendSemanticCandidates(db, exact, modelKey,',
                       'appendSemanticCandidates(db, neighbors, modelKey,',
                       'MAX_SEMANTIC_CANDIDATES - exactRows'):
            if marker == 'MAX_SEMANTIC_CANDIDATES - exactRows':
                self.assertNotIn(marker, index)  # budget also bounds synthetic QA
            else:
                self.assertIn(marker, index)
        self.assertIn('candidateBudget - exactRows', index)
        self.assertIn('!syntheticDatabase', index)
        self.assertIn('parent.getName().startsWith("dpks-device-qa-")', index)
        self.assertIn('return semanticSearchWithBudget(modelKey, normalizedQuestion, limit,',
                      index)

    def test_overloaded_semantic_neighbor_pass_excludes_exact_candidates_in_android_qa(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        index = (folder / "KnowledgeLocalIndex.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        jvm = (ROOT.parent / "test/java/net/gsantner/markor/knowledge/KnowledgeEmbeddingTest.java")
        # The new exclusion must only run for the overloaded neighbor pass.
        self.assertIn('AND NOT EXISTS (SELECT 1 FROM embedding_lsh prior', index)
        self.assertIn('prior.path=l.path AND prior.chunk=l.chunk', index)
        self.assertIn('candidateBudget - exactRows, exact,', index)
        self.assertIn('candidateBudget, null, best', index)
        self.assertIn('step("EMBED-OVERLAP-19", this::checkSyntheticLshOverlapBudget)', qa)
        start = qa.index('private String checkSyntheticLshOverlapBudget()')
        end = qa.index('\n    private ', start + 1)
        fixture = qa[start:end]
        for marker in ('dpks-device-qa-', 'qa-overlap.sqlite',
                       'syntheticSemanticSearchWithBudget(model, exact, 8, 2)',
                       'neighborOnlySourceRecovered=true', 'sourceBytesSealed=true',
                       'removeSandbox(sandbox)'):
            self.assertIn(marker, fixture)
        self.assertNotIn('KnowledgeEmbeddingClient.embed', fixture)
        self.assertIn('overloadedCandidateFixtureIncludesExactNeighborOverlapButNotHiddenSource',
                      jvm.read_text())

    def test_android_quota_experiment_is_cache_only_and_does_not_change_public_search(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        index = (folder / "KnowledgeLocalIndex.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn('MAX_SEMANTIC_CANDIDATES, CandidatePolicy.PRODUCTION)', index)
        self.assertIn('syntheticSemanticSearchWithBudget(final String modelKey,', index)
        self.assertIn('CandidatePolicy.PRODUCTION)', index)
        self.assertIn('syntheticSemanticSearchQuotaWithBudget(final String modelKey,', index)
        self.assertIn('checkSyntheticSearchBudget(candidateBudget)', index)
        self.assertIn('CandidatePolicy.SOURCE_QUOTA)', index)
        self.assertIn('syntheticSemanticSearchSampleQuotaWithBudget(', index)
        self.assertIn('CandidatePolicy.SAMPLE_THEN_QUOTA)', index)
        self.assertIn('syntheticSemanticSearchDedupSampleQuotaWithBudget(', index)
        self.assertIn('CandidatePolicy.DEDUP_SAMPLE_THEN_QUOTA)', index)
        self.assertIn('syntheticSemanticSearchMemorySampleQuotaWithBudget(', index)
        self.assertIn('CandidatePolicy.MEMORY_DEDUP_SAMPLE_QUOTA)', index)
        for marker in ('!syntheticDatabase', 'dpks-device-qa-',
                       'databaseFile.getName().startsWith("qa-")',
                       'SELECT COUNT(*) FROM embedding_notes e',
                       'e.completed=e.chunks AND n.oversized=0',
                       'n.raw_sha256=e.source_sha256',
                       'n.generation=(SELECT value FROM meta',
                       'final int quota = (int) Math.max(1L, remaining / completedSources)',
                       'new int[]{bucket}', 'candidateBudget - accepted',
                       'samplePerSource ? "GROUP BY l.path LIMIT ?"',
                       'CREATE TEMP TABLE qa_seen_lsh_candidates(',
                       'if (temporaryExclusion && db.inTransaction())',
                       'db.endTransaction();',
                       'NOT EXISTS (SELECT 1 FROM qa_seen_lsh_candidates seen',
                       'selected.add(new String[]{c.getString(0)',
                       'INSERT OR IGNORE INTO qa_seen_lsh_candidates(path,chunk)',
                       'insert.executeInsert()',
                       'candidateBudget + Math.min(candidateBudget, 4096)',
                       'final Set<String> inMemorySeen = memoryDedup ? new HashSet<>()',
                       'if (!inMemorySeen.add(key))',
                       'rawScanLimit - sampled',
                       'chunkRange.append(" AND l.chunk>=?")',
                       'chunkRange.append(" AND l.chunk<?")',
                       'false, deduplicate, inMemorySeen, candidateBudget, best'):
            self.assertIn(marker, index)
        self.assertIn('step("EMBED-QUOTA-19", this::checkSyntheticSourceQuotaBudget)', qa)
        start = qa.index('private String checkSyntheticSourceQuotaBudget()')
        end = qa.index('\n    /** Synthetic cache-only post-approval', start)
        fixture = qa[start:end]
        for marker in ('qa-quota-skew.sqlite', 'qa-quota-uniform.sqlite',
                       'qa-quota-dedup.sqlite',
                       'KnowledgeVaultScanner.scan(vault, 8,',
                       'KnowledgeEmbeddingChunks.fromNote(body)',
                       'testIndex.beginEmbedding(paths[i]', 'testIndex.appendEmbeddingBatch(paths[i]',
                       'syntheticSemanticSearchWithBudget(model, exact, 8, budget)',
                       'syntheticSemanticSearchQuotaWithBudget(model, exact, 8, budget)',
                       'syntheticSemanticSearchSampleQuotaWithBudget(model, exact, 8, budget)',
                       'syntheticSemanticSearchDedupSampleQuotaWithBudget(',
                       'syntheticSemanticSearchMemorySampleQuotaWithBudget(',
                       'syntheticSemanticSearchSampleQuotaWithBudget(model, exact, 8, 1)',
                       'quota.get(0).excerptStart', 'matchesIndexedEvidenceSource(paths[i]',
                       'uniformLateExactRecovered=true', 'skewLateOnlyStillMissed=true',
                       'sampleThenQuotaSkewRecovered=true', 'tightSampleBudgetBounded=true',
                       'syntheticScenarios=3', 'dedupLateBestRecovered=true',
                       'memoryDedupLateBestRecovered=true',
                       'overlapTimingTrials=21', 'overlapSampleP50us=',
                       'overlapSampleBaselineTargetFirstTrials=',
                       'policy != 0 && (!target.equals(timed.get(0).relativePath)',
                       'EMBED_QUOTA_TIMING_RECOVERY_LOST',
                       'overlapSampleP95us=', 'overlapTempP50us=',
                       'overlapTempP95us=', 'overlapMemoryP50us=',
                       'overlapMemoryP95us=',
                       'SystemClock.elapsedRealtimeNanos()',
                       'Arrays.sort(microseconds[policy])',
                       'timingsNotRepresentative20k=true',
                       'candidatePolicyUnshipped=true', 'removeSandbox(sandbox)'):
            self.assertIn(marker, fixture)
        self.assertNotIn('KnowledgeEmbeddingClient.embed', fixture)
        self.assertNotIn('actualIndex.', fixture)
        self.assertNotIn('notebook.', fixture)
        jvm = (ROOT.parent / 'test/java/net/gsantner/markor/knowledge/KnowledgeEmbeddingTest.java')
        self.assertIn('sourceQuotaQaFixtureHasOneNearExactBucketAndLateOnlyTarget',
                      jvm.read_text())
        self.assertIn('laterBetterSameBucketFixtureCannotBeResolvedBySourceSamplingAlone',
                      jvm.read_text())

    def test_hybrid_rrf_counts_unique_source_rank_without_duplicate_penalty(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        ranking = (folder / "KnowledgeHybridRanking.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn("int uniqueRank = 0;", ranking)
        self.assertIn("RRF_K + uniqueRank", ranking)
        self.assertIn("duplicateRankInvariant=true", qa)
        self.assertIn("syntheticFusionRecallAt6=4/4", qa)
        self.assertIn("sharedOpposingSourcesTopTwo=true", qa)

    def test_contrastive_claims_and_quotes_do_not_borrow_nearby_citations(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        audit = (folder / "KnowledgeLlmCitationAudit.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn("isContrastiveClauseSeparator(", audit)
        self.assertIn("CONTRASTIVE_CONNECTORS", audit)
        self.assertIn("isProseBoundary(visible, i, lineEnd)", audit)
        self.assertIn("isContrastiveClauseSeparator(text, i, to)", audit)
        self.assertIn("quoteContrastLaunderingRejected=true", qa)
        self.assertIn("contrastiveClauseIsolation=true", qa)
        self.assertIn("ordinaryCommaPreserved=true", qa)

    def test_citation_numeric_warnings_check_each_claimed_value(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        audit = (folder / "KnowledgeLlmCitationAudit.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn("!source.numbers.containsAll(numbers)", audit)
        self.assertIn("numbers.isEmpty() && !source.numbers.isEmpty()", audit)
        self.assertIn('step("CITE-ANCHOR-19",', qa)
        self.assertIn("partialNumberOverlapFlagged=true", qa)

    def test_markdown_reference_spacing_and_escaped_backticks_stay_in_citation_audit(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        audit = (folder / "KnowledgeLlmCitationAudit.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn("final int maximum = Math.min(text.length(), end + 64);", audit)
        self.assertIn("isLineBreak(character) && breaks == 0", audit)
        self.assertIn("answer.charAt(at) != '`' || isEscapedAt(answer, at)", audit)
        self.assertIn("answer.charAt(end) != '`' || isEscapedAt(answer, end)", audit)
        self.assertIn('step("CITE-COVER-19",', qa)
        self.assertIn("softWrappedReferenceExcluded=true", qa)
        self.assertIn("escapedBacktickHandled=true", qa)

    def test_hybrid_shared_source_excerpt_preserves_literal_evidence_and_consent(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        evidence = (folder / "KnowledgeLlmEvidence.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn("chooseHybridExcerpt(final String question,", evidence)
        self.assertIn("adjacentPhraseStart(foldForOffsets(lexicalExcerpt), terms)", evidence)
        self.assertIn("KnowledgeLlmEvidence.chooseHybridExcerpt(question,", hub)
        self.assertIn("KnowledgeEmbeddingChunks.atOffset(", hub)
        self.assertIn("matchesIndexedEvidenceSource(relativePath,", hub)
        self.assertIn("new KnowledgeLlmEvidence.ConsentSeal(", hub)
        for marker in ("sharedSourceLexicalPhraseVisible=true",
                       "strongerVectorRetained=true", "russianPrefixPassageSupported=true"):
            self.assertIn(marker, qa)

    def test_llm_excerpt_uses_same_search_terms_and_phrase_priority(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        parser = (folder / "KnowledgeMarkdownMetadata.java").read_text()
        evidence = (folder / "KnowledgeLlmEvidence.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn("final List<String> selected = ftsEvidenceTerms(question);", parser)
        self.assertIn("KnowledgeMarkdownMetadata.ftsEvidenceTerms(question)", evidence)
        self.assertLess(evidence.index("adjacentPhraseStart(folded, terms)"),
                        evidence.index("bestCoverageStart(folded, terms)"))
        self.assertLess(evidence.index("bestCoverageStart(folded, terms)"),
                        evidence.index("firstTokenPrefixStart(folded, term, 0)"))
        self.assertIn('step("CITE-EXCERPT-19",', qa)
        self.assertIn("EXCERPT_PHRASE_PRIORITY_LOST", qa)
        self.assertIn("multiTermCoverageAligned=true", qa)

    def test_llm_answer_warns_when_sources_change_during_generation(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        self.assertEqual(2, hub.count("consentEvidenceStillCurrent(seals, generation)"))
        network = hub.index("KnowledgeLlmClient.ask(endpoint, model, apiKey,")
        after = hub.index("final boolean sourceStillCurrentAfterReply =", network)
        audit = hub.index("KnowledgeLlmCitationAudit.inspect(answer, excerpts)", after)
        self.assertLess(network, after)
        self.assertLess(after, audit)
        self.assertIn("R.string.knowledge_llm_sources_changed_after_reply", hub)
        for locale in ("values", "values-ru"):
            names = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_llm_sources_changed_after_reply", names)

    def test_llm_refuses_explicit_incomplete_provider_response(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        client = (folder / "KnowledgeLlmClient.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        for token in ("IncompleteResponseException", "validatedAnswer(",
                      "finish_reason", "MAX_ANSWER_CHARS"):
            self.assertIn(token, client)
        self.assertNotIn("answer.substring(0, 12_000)", client)
        self.assertLess(hub.index("consentEvidenceStillCurrent(seals, generation)"),
                        hub.index("KnowledgeLlmClient.ask(endpoint, model, apiKey,"))
        self.assertIn("R.string.knowledge_llm_incomplete_response", hub)
        self.assertIn('step("CITE-RESPONSE-19",', qa)
        for locale in ("values", "values-ru"):
            names = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_llm_incomplete_response", names)

    def test_stress_20k_runs_android_retrieval_quality_and_timing_fixture(self):
        qa = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn("benchmarkSynthetic20kRetrieval(testIndex)", qa)
        for marker in ("i < 48", "i >= total - 4",
                       "Crimson cedar supports a wholly synthetic claim",
                       "Crimson cedar contradicts a wholly synthetic claim",
                       "STRESS_PHRASE_RECALL_OR_ORDER", "phraseRecallAt6=4/4",
                       "retrievalP50us=", "retrievalP95us=", "retrievalTrials=21"):
            self.assertIn(marker, qa)

    def test_stress_20k_paging_benchmark_checks_both_boundaries_every_trial(self):
        qa = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn('stress ? benchmarkSynthetic20kPaging(testIndex) : ""', qa)
        self.assertIn('+ pagingMetrics', qa)
        start = qa.index('private String benchmarkSynthetic20kPaging(')
        end = qa.index('private static String synthetic20kPath(', start)
        fixture = qa[start:end]
        for marker in ('final int pageSize = 60;', 'new long[2][21]',
                       'attempt = -2', 'ensureRunning();',
                       'testIndex.searchPage("", 0, pageSize)',
                       'testIndex.searchPage(', 'STRESS_NOTES + pageSize, pageSize',
                       'first.total != STRESS_NOTES', 'first.nextOffset != pageSize',
                       'last.total != STRESS_NOTES', 'last.offset != lastOffset',
                       'last.nextOffset != -1', 'synthetic20kPath(lastOffset)',
                       'synthetic20kPath(STRESS_NOTES - 1)',
                       'STRESS_PAGING_FIRST_MISMATCH', 'STRESS_PAGING_LAST_MISMATCH',
                       'Arrays.sort(microseconds[0])', 'Arrays.sort(microseconds[1])',
                       'pagingTrials=21', 'pagingPageSize=60',
                       'pagingFirstP50us=', 'pagingFirstP95us=',
                       'pagingLastP50us=', 'pagingLastP95us=',
                       'pagingBoundaryPathsVerified=true'):
            self.assertIn(marker, fixture)
        # Source paths are checked in memory but never added to the report.
        self.assertNotIn('relativePath +', fixture)

    def test_stress_20k_samples_only_redacted_whole_process_resource_metrics(self):
        qa = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDeviceQaRunner.java").read_text()
        start = qa.index("final long pssBeforeKiB = stress ?")
        end = qa.index("ensureRunning();", start)
        interval = qa[start:end]
        self.assertLess(interval.index("sampledProcessPssKiB()"),
                        interval.index("final long indexStart = SystemClock.elapsedRealtime();"))
        self.assertLess(interval.index("final long indexMillis ="),
                        interval.index("final long pssAfterKiB ="))
        self.assertLess(interval.index("final long cpuBeforeMillis ="),
                        interval.index("final KnowledgeLocalIndex.SyncResult first ="))
        self.assertLess(interval.index("final KnowledgeLocalIndex.SyncResult first ="),
                        interval.index("final long cpuAfterMillis ="))
        for marker in ('Debug.getPss()', 'Process.getElapsedCpuTime()',
                       'PowerManager.THERMAL_STATUS_NONE',
                       'Build.VERSION.SDK_INT < Build.VERSION_CODES.Q',
                       'processCpuMillis=', 'processPssBeforeKiB=',
                       'processPssAfterKiB=', 'thermalBefore=',
                       'thermalAfter=', 'powerSaveBefore=', 'powerSaveAfter=',
                       'processPssIsSampleNotPeak=true',
                       '"unavailable"', 'sampledThermalStatus()',
                       'sampledPowerSaveMode()', 'manager.isPowerSaveMode()'):
            self.assertIn(marker, qa)
        self.assertNotIn('ActivityManager.getRunningAppProcesses()', qa)
        self.assertNotIn('getRunningTasks(', qa)

    def test_llm_quote_attribution_uses_nearby_citations_with_visible_warnings(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        audit = (folder / "KnowledgeLlmCitationAudit.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        for marker in ("nearestLocalCitations(", "containsSentenceBreak(",
                       "MAX_LOCAL_CITATION_GAP", "mismatchedQuoteCitations"):
            self.assertIn(marker, audit)
        self.assertIn('R.string.knowledge_llm_mismatched_quote_citations', hub)
        self.assertIn('step("CITE-LOCAL-19",', qa)
        for locale in ("values", "values-ru"):
            names = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_llm_mismatched_quote_citations", names)

    def test_llm_structural_citation_coverage_cannot_use_markdown_code(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        audit = (folder / "KnowledgeLlmCitationAudit.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        for marker in ("maskMarkdownCode(answer)", "countUncitedProseSpans(",
                       "uncitedProseSpans", "uncitedSubstantiveSpan("):
            self.assertIn(marker, audit)
        for marker in ("isEscapedBracket(", "isMarkdownLinkLabel(",
                       "SourceLexicon", "MAX_EXCERPT_CHARS"):
            self.assertIn(marker, audit)
        for marker in ("maskMarkdownNonProse(answer)", "REFERENCE_DEFINITION",
                       "AUTOLINK", "markdownLinkDestinationEnd(",
                       "maskHtmlTagsAndRawSections(visible)", "htmlRawClosingEnd(",
                       "htmlTagEnd("):
            self.assertIn(marker, audit)
        for marker in ("sentenceBoundaryEnd(", "citationStartingAt(",
                       "isMarkdownAtxHeading(", "isLineBreak(", "nextLineStart("):
            self.assertIn(marker, audit)
        self.assertIn("R.string.knowledge_llm_uncited_prose_spans", hub)
        self.assertIn('step("CITE-COVER-19",', qa)
        self.assertIn('htmlNonProseExcluded=true', qa)
        self.assertIn('htmlVisibleTextPreserved=true', qa)
        self.assertIn("containsNumericDigit(label)", audit)
        self.assertIn("Character.isDigit(point)", audit)
        self.assertIn("isNumericCitationCluster(reference)", audit)
        self.assertIn("unicodeDigitSpoofRejected=true", qa)
        for locale in ("values", "values-ru"):
            names = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_llm_uncited_prose_spans", names)

    def test_llm_numeric_and_distinctive_anchor_hints_are_localized_and_bounded(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        audit = (folder / "KnowledgeLlmCitationAudit.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        for marker in ("NON_ANCHOR_WORDS", "informativeTerms(", "NUMERIC_LITERAL",
                       "numericTokens(", "numericMismatchedCitations",
                       "Flag.Kind.NUMERIC_MISMATCH", "source.numbers.containsAll(numbers)"):
            self.assertIn(marker, audit)
        for marker in ("knowledge_llm_numeric_mismatch", "knowledge_llm_flagged_numeric",
                       "review.numericMismatchedCitations"):
            self.assertIn(marker, hub)
        for marker in ("numericMismatchFlagged=true", "genericWordConflictsExcluded=true"):
            self.assertIn(marker, qa)
        for locale in ("values", "values-ru"):
            names = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_llm_numeric_mismatch", names)
            self.assertIn("knowledge_llm_flagged_numeric", names)

    def test_lexical_evidence_boosts_short_phrases_without_dropping_fallback(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        index = (folder / "KnowledgeLocalIndex.java").read_text()
        parser = (folder / "KnowledgeMarkdownMetadata.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        first = index.index('final String phrase = KnowledgeMarkdownMetadata.ftsEvidencePhraseQuery(')
        strict = index.index('safe.replace(" OR ", " ")', first)
        fallback = index.index('appendEvidenceHits(db, safe, generation', strict)
        self.assertLess(first, strict)
        self.assertLess(strict, fallback)
        for marker in ('ftsEvidencePhraseQuery(final String question)',
                       'selected.subList(0, Math.min(selected.size(), 8))',
                       'private static boolean isQuestionFiller('):
            self.assertIn(marker, parser)
        self.assertIn('step("LEX-PHRASE-19",', qa)
        self.assertIn('PHRASE_OR_TITLE_PRIORITY_OR_CONFLICT_LOSS', qa)
        self.assertIn('titlePriorityWithinAllPass=true', qa)
        self.assertIn('titleEvidenceTermMatches(title, titleTerms)', index)
        self.assertIn('limit * 2, limit,', index)
        self.assertIn('"WHERE documents_fts.title MATCH ? "', index)
        self.assertIn('titleTerms, result, seen, true', index)
        self.assertIn('Collections.sort(candidates,', index)
        self.assertIn('static int titleEvidenceTermMatches(', parser)

    def test_bounded_evidence_query_and_verified_source_diversity_tie_break(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        selector = (folder / "KnowledgeLlmEvidence.java").read_text()
        parser = (folder / "KnowledgeMarkdownMetadata.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        for marker in ("repeatsSelectedExcerpt(", "bestDuplicate",
                       "Collections.sort(selected)", "MAX_LEXICAL_CANDIDATES"):
            self.assertIn(marker, selector)
        self.assertIn("MAX_EVIDENCE_QUESTION_CHARS = 1200", parser)
        self.assertIn("question.length() > 1200", hub)

    def test_embedding_vectors_are_revision_sealed_before_api_upload_or_search(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        index = (folder / "KnowledgeLocalIndex.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        for marker in ("embeddingSourceUnchanged(note, sourceSha256)",
                       "index.matchesIndexedEvidenceSource(note.relativePath,",
                       "index.beginEmbedding(note.relativePath,",
                       "index.appendEmbeddingBatch(note.relativePath,"):
            self.assertIn(marker, hub)
        self.assertEqual(3, hub.count("embeddingSourceUnchanged(note, sourceSha256)"))
        for marker in ("ALTER TABLE embedding_notes ADD COLUMN source_sha256 BLOB",
                       "n.raw_sha256=e.source_sha256", "MessageDigest.isEqual(sourceSha256,",
                       'note.put("source_sha256", sourceSha256)'):
            self.assertIn(marker, index)
        self.assertIn('step("EMBED-SOURCE-19",', qa)
        self.assertIn("UNSEALED_LEGACY_VECTOR_REUSED", qa)

    def test_llm_evidence_uses_sealed_raw_source_in_both_retrieval_paths(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        index = (folder / "KnowledgeLocalIndex.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        # Two retrieval paths, remote embedding upload, local E5 indexing,
        # and the same post-consent send gate. Neither path trusts stale files.
        # M6 has its own manually labelled, sealed retrieval route.
        personal = hub.split("static final class PersonalizationCandidate", 1)[1].split(
            "private void prepareLlmEvidence(", 1)[0]
        self.assertEqual(1, personal.count("index.matchesIndexedEvidenceSource("))
        self.assertIn("consentEvidenceStillCurrent(Collections.singletonList(candidate.seal), generation)", personal)
        self.assertEqual(4, hub.replace(personal, "", 1).count("index.matchesIndexedEvidenceSource("))
        # Registered policy review also reads raw bytes, but does not use
        # the indexed-evidence retrieval path. Check its independent seal
        # separately rather than conflating the two contracts.
        policy = hub.split("JSONObject policyBatchSelection(", 1)[1].split("\n    }", 1)[0]
        self.assertIn("final SelectedSource source = readSelectedSource(path)", policy)
        self.assertIn("KnowledgeBookReviewGuard.verifyForReview(this, path, source.text)", policy)
        self.assertIn('put("sha256", sha256Hex(source.bytes))', policy)
        self.assertEqual(1, personal.count("final SelectedSource source = readSelectedSource("))
        self.assertEqual(4, hub.replace(policy, "", 1).replace(personal, "", 1).count(
            "final SelectedSource source = readSelectedSource("))
        self.assertIn("embeddingSourceUnchanged(note,", hub)
        self.assertIn("currentBytes.length != size", index)
        self.assertIn("KnowledgeLlmEvidence.matchesIndexedBytes(c.getBlob(0), currentBytes)", index)
        self.assertIn("ALTER TABLE notes ADD COLUMN raw_sha256 BLOB", index)
        self.assertIn("matchesStoredBody(db, existingId,", index)
        self.assertIn("V3_SOURCE_SEAL_MIGRATION_MISMATCH", qa)

    def test_manual_local_e5_streams_the_full_snapshot_without_note_text_preview(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        preview = hub.split("private void prepareLocalEmbeddingBuild(", 1)[1].split(
            "private void startLocalEmbeddingBuild(", 1)[0]
        run = hub.split("private void startLocalEmbeddingBuild(", 1)[1].split(
            "private void cancelEmbeddingBuild(", 1)[0]
        self.assertIn("selectedSnapshot.notes", preview)
        self.assertIn("final List<KnowledgeVaultScanner.Note> ready", preview)
        self.assertNotIn("MAX_EMBED_NOTES_PER_RUN", preview)
        self.assertNotIn("readSelectedSource(", preview)
        self.assertIn("final SelectedSource source = readSelectedSource(", run)
        self.assertIn("KnowledgeE5LocalChunks.fromNote(", run)
        self.assertIn("index.appendEmbeddingBatch(", run)
        self.assertIn("embeddingSourceUnchanged(note, sourceSha)", run)

    def test_real_e5_smoke_is_explicit_and_uses_no_vault_content(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        dialog = (folder / "KnowledgeModelSettingsDialog.java").read_text()
        smoke = hub.split("private void runLocalE5Smoke(", 1)[1].split(
            "private void runE5TokenizerGoldenQa(", 1)[0]
        self.assertIn("confirmLocalE5Run(entry)", dialog)
        self.assertIn("e5LocalSmoke.run(entry)", dialog)
        self.assertIn("KnowledgeE5LocalClient", smoke)
        self.assertIn("KnowledgeE5GoldenQa.PURPOSES[i]", smoke)
        self.assertIn("KnowledgeE5GoldenQa.TEXTS[i]", smoke)
        self.assertIn("KnowledgeE5EmbeddingGoldenExport.json(", smoke)
        self.assertIn("KnowledgeE5RuntimeTimings.fourSampleRows(", smoke)
        self.assertIn("KnowledgeE5RuntimeTimings.workerPssMiB(", smoke)
        self.assertIn("KnowledgeE5RuntimeTimings.workerVmHwmMiB(", smoke)
        self.assertIn("SystemClock.elapsedRealtimeNanos() - tokenStarted", smoke)
        self.assertIn("SystemClock.elapsedRealtimeNanos() - inferenceStarted", smoke)
        self.assertIn("knowledge_models_e5_local_copy_golden", smoke)
        self.assertNotIn("readSelectedSource(", smoke)
        self.assertNotIn("KnowledgeLocalIndex", smoke)

    def test_manual_e5_latency_labels_match_in_both_locales(self):
        for locale in ("values", "values-ru"):
            resource = ROOT / f"res/{locale}/knowledge_strings.xml"
            strings = {entry.attrib.get("name"): "".join(entry.itertext())
                       for entry in ET.parse(resource).getroot()}
            report = strings["knowledge_models_e5_local_smoke_report"]
            for placeholder in ("%1$d", "%2$d", "%3$d", "%4$.3f",
                                "%5$s", "%6$s", "%7$s"):
                self.assertIn(placeholder, report)
            self.assertIn("Binder", report)
            self.assertIn("PSS", report)
            self.assertIn("VmHWM", report)
            self.assertTrue("warm-up" in report or "прогрева" in report)

    def test_real_e5_memory_ipc_is_sourced_from_isolated_worker_only(self):
        base = ROOT.parent
        service = (base / "flavorAtest/java/net/gsantner/markor/knowledge/"
                   "KnowledgeE5LocalInferenceService.java").read_text()
        client = (base / "flavorAtest/java/net/gsantner/markor/knowledge/"
                  "KnowledgeE5LocalClient.java").read_text()
        protocol = (ROOT / "java/net/gsantner/markor/knowledge/"
                    "KnowledgeE5LocalProtocol.java").read_text()
        self.assertIn("workerPssBeforeKiB = KnowledgeOnnxWorkerMemory.samplePssKiB()", service)
        self.assertIn("KnowledgeOnnxRssHighWater.readSelf()", service)
        for key in ("PSS_BEFORE_KIB", "PSS_CURRENT_KIB", "RSS_HIGH_WATER_KIB"):
            self.assertIn(key, service)
            self.assertIn(key, client)
            self.assertIn(key, protocol)
        self.assertIn("snapshot.valid()", client)
        self.assertNotIn("readSelectedSource(", service)
        for flavor in ("flavorDefault", "flavorGplay"):
            stub = (base / f"{flavor}/java/net/gsantner/markor/knowledge/"
                    "KnowledgeE5LocalClient.java").read_text()
            self.assertIn("KnowledgeE5LocalProtocol.Memory openMemory() { return null; }", stub)
            self.assertIn("KnowledgeE5LocalProtocol.Memory lastMemory() { return null; }", stub)
            self.assertIn("static boolean available() { return false; }", stub)

    def test_llm_post_consent_source_revision_is_checked_before_network_send(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        evidence = (folder / "KnowledgeLlmEvidence.java").read_text()
        qa = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        personal = hub.split("static final class PersonalizationCandidate", 1)[1].split(
            "private void prepareLlmEvidence(", 1)[0]
        self.assertEqual(1, personal.count("new KnowledgeLlmEvidence.ConsentSeal("))
        self.assertEqual(2, hub.replace(personal, "", 1).count("new KnowledgeLlmEvidence.ConsentSeal("))
        guard = hub.index("if (!consentEvidenceStillCurrent(seals, generation))")
        network = hub.index("KnowledgeLlmClient.ask(endpoint, model, apiKey,", guard)
        self.assertLess(guard, network)
        for marker in ("scanGeneration.get() != consentGeneration",
                       "seal.matchesCurrentBytes(current.bytes)",
                       "index.matchesIndexedEvidenceSource(seal.relativePath,"):
            self.assertIn(marker, hub)
        self.assertIn("rawDigest = rawSha256(approvedBytes)", evidence)
        self.assertIn('step("CITE-SEND-19",', qa)
        self.assertIn("SAME_METADATA_EDIT_NOT_REJECTED", qa)
        for locale in ("values", "values-ru"):
            names = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_llm_sources_changed_before_send", names)

    def test_m0_network_clients_require_scoped_approval_before_connection(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        gate = (folder / "KnowledgeNetworkApproval.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        llm = (folder / "KnowledgeLlmClient.java").read_text()
        embedding = (folder / "KnowledgeEmbeddingClient.java").read_text()
        for marker in ("Purpose.EMBEDDING_INDEX", "Purpose.EMBEDDING_QUERY",
                       "Purpose.GENERATION", "MessageDigest.isEqual", "synchronized void revoke",
                       "providerFor(target)"):
            self.assertIn(marker, gate)
        self.assertLess(llm.index("approval.consume("),
                        llm.index("endpoint.openConnection()"))
        self.assertLess(embedding.index("approval.consume("),
                        embedding.index("endpoint.openConnection()"))
        for marker in ("KnowledgeNetworkApproval.forIndex(endpoint, model,",
                       "KnowledgeNetworkApproval.forQuery(endpoint, model, question)",
                       "KnowledgeNetworkApproval.forAnswer(endpoint, model, exactPreview)",
                       "activeIndexApproval.revoke()"):
            self.assertIn(marker, hub)

    def test_embedding_bulk_consent_previews_the_exact_hash_bound_outgoing_plan(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        gate = (folder / "KnowledgeNetworkApproval.java").read_text()
        index = (folder / "KnowledgeLocalIndex.java").read_text()
        self.assertIn("outgoing.setText(exactPreview.toString())", hub)
        self.assertIn("inputs.add(chunk.text)", hub)
        self.assertIn("reviewedBatches.add(inputs)", hub)
        self.assertIn("index.previewEmbeddingResumeOffset(", hub)
        self.assertIn("from != prepared.resumeFrom", hub)
        self.assertIn("indexBatchHashes.get(used), digest(outgoingText)", gate)
        self.assertIn("verifyCurrentNote(db, path, modified, size, sourceSha256)", index)
        for locale in ("values", "values-ru"):
            names = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_embedding_exact_preview_help", names)

    def test_network_failure_matrix_is_loopback_only_and_synthetic(self):
        # The Android source root is app/src/main; tests live under app/src/test.
        test = ROOT.parent / "test/java/net/gsantner/markor/knowledge/KnowledgeNetworkTransportTest.java"
        source = test.read_text()
        for marker in ("127.0.0.1", "missingOrMismatchedConsentSendsNoHttpRequest",
                       "embeddingUploadsOnlyReviewedOrderedChunks",
                       "serverErrorsAndMalformedRepliesNeverRetryAutomatically",
                       "redirectCannotForwardPrivateTextOrKeyToAnotherServer",
                       "interruptedCallIsRefusedBeforeSocketOpen",
                       "stoppedEndpointFailsWithoutHiddenCloudFallback"):
            self.assertIn(marker, source)
        gradle = (ROOT.parent.parent / "build.gradle").read_text()
        self.assertIn("testImplementation 'org.json:json:20240303'", gradle)

    def test_m1_resumable_download_requires_digest_and_exact_http_range(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        download = (folder / "KnowledgeModelDownload.java").read_text()
        shelf = (folder / "KnowledgeModelFiles.java").read_text()
        ui = (folder / "KnowledgeModelSettingsDialog.java").read_text()
        for marker in ('connection.setRequestProperty("Range", "bytes=" + checkpoint + "-")',
                       'checkedContentRange(',
                       'responseBytes != range[0]',
                       'files.importResumed('):
            self.assertIn(marker, download)
        for marker in ('"resume-" + expectedSha256', 'digest.update(buffer, 0, count)',
                       'expectedSha256.equals(hex(digest.digest()))',
                       'synchronized void discardResume('):
            self.assertIn(marker, shelf)
        self.assertIn('beginTrustedDownload(', ui)
        for locale in ("values", "values-ru"):
            names = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for label in ("knowledge_models_resume_continue",
                          "knowledge_models_resume_restart", "knowledge_models_resume_failed"):
                self.assertIn(label, names)

    def test_m1_unsatisfiable_http_range_is_bounded_and_digest_checked(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        download = (folder / "KnowledgeModelDownload.java").read_text()
        jvm = (ROOT.parent / "test/java/net/gsantner/markor/knowledge/"
               "KnowledgeModelDownloadTest.java").read_text()
        for marker in ('UNSATISFIABLE_RANGE', 'status == 416 && checkpoint > 0',
                       'files.importResumed(', 'files.discardResume(',
                       'restartedAfterUnsatisfiable = true',
                       'redirect--; // A restart is not an HTTP redirect.'):
            self.assertIn(marker, download)
        for regression in ('completeCheckpointIsVerifiedLocallyAfterHttp416',
                           'staleCheckpointRestartsOnceAfterStrictHttp416',
                           'invalidHttp416DoesNotDiscardCheckpointOrRetry',
                           'invalidCompleteCheckpointCannotBeInstalledOnHttp416',
                           'repeatedHttp416NeverLoopsForever'):
            self.assertIn(regression, jvm)

    def test_m1_active_import_is_not_pruned_by_another_shelf_instance(self):
        model = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeModelFiles.java").read_text()
        jvm = (ROOT.parent / "test/java/net/gsantner/markor/knowledge/"
               "KnowledgeModelFilesTest.java").read_text()
        for marker in ('TEMP_FILE_GRACE_MS', 'new RandomAccessFile(pending, "rw")',
                       'new RandomAccessFile(temporary, "rw")',
                       'ownership.getChannel().lock()', 'discardAbandonedTemporary(file)',
                       'ownership.getChannel().tryLock()', 'OverlappingFileLockException'):
            self.assertIn(marker, model)
        self.assertIn('listingThroughAnotherShelfCannotDeleteActiveModelImport', jvm)
        self.assertIn('Cross-instance cleanup removed an active transfer', jvm)

    def test_m1_resumable_checkpoint_is_exclusive_across_shelf_instances(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        shelf = (folder / "KnowledgeModelFiles.java").read_text()
        diagnostic = (folder / "KnowledgeModelTransferDiagnostic.java").read_text()
        jvm = (ROOT.parent / "test/java/net/gsantner/markor/knowledge/"
               "KnowledgeModelFilesTest.java").read_text()
        for marker in ('new RandomAccessFile(part, "rw")',
                       'new RandomAccessFile(pending, "rw")',
                       'ownership.getChannel().tryLock()',
                       'ownership.setLength(0)',
                       '"Model transfer already in progress"'):
            self.assertIn(marker, shelf)
        self.assertIn('return "TRANSFER_BUSY"', diagnostic)
        self.assertIn('secondShelfCannotRestartOrDiscardActiveTrustedCheckpoint', jvm)

    def test_m1_model_package_readiness_is_not_inferred_from_weight_file(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        contract = (folder / "KnowledgeModelPackageContract.java").read_text()
        ui = (folder / "KnowledgeModelSettingsDialog.java").read_text()
        for marker in ("SCHEMA_VERSION = 1", "PINNED_REVISION", "LICENSE_REVIEW",
                       "MODEL_CONFIG", "EMBEDDING_POOLING", "CHAT_TEMPLATE",
                       "RERANKER_SCORE", "FEATURE_LABEL_SCHEMA",
                       "VALIDATED_ANDROID_BACKEND", "UNSUPPORTED_ROLE_FORMAT",
                       "boolean runnable()"):
            self.assertIn(marker, contract)
        self.assertIn("KnowledgeModelPackageContract.inspect(entry)", ui)
        self.assertIn("packageRequirementName(requirement)", ui)
        for locale in ("values", "values-ru"):
            names = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for item in ("knowledge_models_package_report", "knowledge_models_req_revision",
                         "knowledge_models_req_tokenizer", "knowledge_models_req_backend",
                         "knowledge_models_req_features"):
                self.assertIn(item, names)

    def test_m1_package_import_is_manual_atomic_and_never_starts_inference(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        dialog = (folder / "KnowledgeModelSettingsDialog.java").read_text()
        manifest = (folder / "KnowledgeModelPackageManifest.java").read_text()
        store = (folder / "KnowledgeModelPackageStore.java").read_text()
        for snippet in ("Intent.EXTRA_ALLOW_MULTIPLE", "KnowledgeModelPackageManifest.readBounded",
                        "modelPackages.install(json, sidecars, entry)",
                        "REQUEST_IMPORT_MODEL_PACKAGE", "modelPackages ="):
            self.assertIn(snippet, hub)
        self.assertIn("packageImporter.pick(entry)", dialog)
        self.assertIn("packages.forget(entry)", dialog)
        for snippet in ("MAX_MANIFEST_BYTES", "MAX_SIDECAR_BYTES", "exactKeys(",
                        'name.contains("..")', "requireWeight("):
            self.assertIn(snippet, manifest)
        for snippet in ("registeredWeightMatches(entry)", "copyExact(",
                        "staging.renameTo(destination)", "removeKnownFiles(staging)"):
            self.assertIn(snippet, store)
        self.assertIn("return false;", (folder / "KnowledgeModelPackageContract.java").read_text())
        for locale in ("values", "values-ru"):
            names = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for key in ("knowledge_models_package_import", "knowledge_models_package_remove",
                        "knowledge_models_package_importing", "knowledge_models_package_failed",
                        "knowledge_models_package_present"):
                self.assertIn(key, names)

    def test_m1_package_audit_is_explicit_read_only_and_cancelable(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        dialog = (folder / "KnowledgeModelSettingsDialog.java").read_text()
        store = (folder / "KnowledgeModelPackageStore.java").read_text()
        for marker in ("this::auditModelPackage", "modelPackages.audit(",
                       "modelGeneration.get() == operation", "cancelModelImport()"):
            self.assertIn(marker, hub)
        self.assertIn("auditor.verify(entry)", dialog)
        self.assertIn("knowledge_models_package_audit", dialog)
        for marker in ("synchronized Audit audit(", "entry.sha256.equals(weightHash)",
                       "component.sha256.equals(actual)", "basicJsonObject(",
                       "MAX_JSON_PREFLIGHT_BYTES", "MAX_JSON_DEPTH"):
            self.assertIn(marker, store)
        for locale in ("values", "values-ru"):
            labels = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for key in ("knowledge_models_package_audit", "knowledge_models_package_audit_report",
                        "knowledge_models_package_audit_progress",
                        "knowledge_models_package_audit_failed",
                        "knowledge_models_package_audit_json_warning"):
                self.assertIn(key, labels)

    def test_m1_container_probe_is_bounded_and_cannot_mark_runtime_ready(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        code = (folder / "KnowledgeModelContainerProbe.java").read_text()
        store = (folder / "KnowledgeModelPackageStore.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        for marker in ("MAX_GGUF_METADATA_SCAN", "MAX_GGUF_KEYS",
                       "MAX_ARRAY_MEMBERS", "MAX_ONNX_FIELDS", "readVarint(",
                       '"general.architecture"', '"tokenizer.ggml.model"',
                       "readOpsetDeclaration(", "checkInterrupted("):
            self.assertIn(marker, code)
        self.assertIn("KnowledgeModelContainerProbe.inspect(weight, entry.format)", store)
        self.assertIn("containerPreflightLabel(result.container)", hub)
        self.assertIn("KnowledgeModelContainerProbe.State.INVALID", hub)
        self.assertIn("return false;", (folder / "KnowledgeModelPackageContract.java").read_text())
        for locale in ("values", "values-ru"):
            labels = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for key in ("knowledge_models_container_gguf", "knowledge_models_container_onnx",
                        "knowledge_models_container_invalid", "knowledge_models_container_partial"):
                self.assertIn(key, labels)

    def test_m1_tensor_and_graph_declarations_are_bounded_preflight_only(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        probe = (folder / "KnowledgeModelContainerProbe.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        for marker in ("MAX_GGUF_TENSOR_INFOS", "MAX_GGUF_DESCRIPTOR_SCAN",
                       "MAX_ONNX_GRAPH_FIELDS", "MAX_ONNX_GRAPH_NODES",
                       "inspectGgufTensorDescriptors(", "inspectOnnxGraph(",
                       "inspectOnnxNode(", "offset % alignment", "skipWire("):
            self.assertIn(marker, probe)
        for marker in ("result.tensorDescriptors", "result.graphNodes",
                       "result.graphInputs", "result.graphOutputs", "result.operatorHints"):
            self.assertIn(marker, hub)
        for locale in ("values", "values-ru"):
            labels = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for key in ("knowledge_models_container_gguf_descriptors",
                        "knowledge_models_container_onnx_graph",
                        "knowledge_models_container_detail_read"):
                self.assertIn(key, labels)

    def test_onnx_typeproto_preflight_remains_bounded_and_diagnostic_only(self):
        probe = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeModelContainerProbe.java").read_text()
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        for marker in ("MAX_ONNX_TYPED_VALUES", "MAX_ONNX_VALUE_INFO_BYTES",
                       "MAX_ONNX_SHAPE_DIMS", "inspectOnnxValueInfo(",
                       "inspectOnnxType(", "inspectOnnxShape(", "boundedOnnxEnd("):
            self.assertIn(marker, probe)
        for marker in ("result.typedInputs", "result.typedOutputs",
                       "result.signatureHints", "knowledge_models_container_onnx_signatures"):
            self.assertIn(marker, hub)
        for locale in ("values", "values-ru"):
            labels = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_models_container_onnx_signatures", labels)

    def test_gguf_storage_extents_are_known_type_only_without_inference(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        probe = (folder / "KnowledgeModelContainerProbe.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        for marker in ("knownGgufTensorBytes(", "axes[0] % blockSize",
                       "Long.MAX_VALUE / blockBytes", "tensorExtentsUnknown",
                       "declaredBytes[i] > data.length() - startOfData - offset"):
            self.assertIn(marker, probe)
        for marker in ("result.tensorExtentsChecked", "result.tensorExtentsUnknown",
                       "knowledge_models_container_gguf_extents"):
            self.assertIn(marker, hub)
        for locale in ("values", "values-ru"):
            labels = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_models_container_gguf_extents", labels)

    def test_onnx_opset_domain_linkage_is_bounded_advisory_only(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        probe = (folder / "KnowledgeModelContainerProbe.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        for marker in ("MAX_ONNX_DOMAINS", "readOnnxDomain(",
                       "safeOnnxDomainHint(", "customNodesMissingImport",
                       "duplicateOpsetDomains", "referencedDomains",
                       "importedDomains"):
            self.assertIn(marker, probe)
        for marker in ("result.opsetHints", "result.customDomainNodes",
                       "result.customNodesMissingImport", "result.duplicateOpsetDomains",
                       "knowledge_models_container_onnx_opset_domains"):
            self.assertIn(marker, hub)
        for locale in ("values", "values-ru"):
            labels = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_models_container_onnx_opset_domains", labels)

    def test_onnx_operator_inventory_shows_import_not_backend_support(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        probe = (folder / "KnowledgeModelContainerProbe.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        for marker in ("MAX_ONNX_OPERATOR_KINDS", "class OperatorKey",
                       "LinkedHashMap", "operatorInventoryHints", "undecodedOperatorNodes",
                       "ambiguousDomains"):
            self.assertIn(marker, probe)
        for marker in ("result.distinctOperatorKinds", "result.undecodedOperatorNodes",
                       "result.operatorInventoryHints", "knowledge_models_container_onnx_inventory"):
            self.assertIn(marker, hub)
        for locale in ("values", "values-ru"):
            labels = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_models_container_onnx_inventory", labels)

    def test_model_m1_onnx_schema_revision_snapshot_is_explicitly_bounded(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        catalog = (folder / "KnowledgeOnnxSchemaCatalog.java").read_text()
        probe = (folder / "KnowledgeModelContainerProbe.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        for marker in ("MAX_SNAPSHOT_OPSET = 25", '"MatMul"', '"Add"',
                       '"LayerNormalization"', '"Gelu"', "BEYOND_SNAPSHOT",
                       "BEFORE_INTRODUCTION", "UNRESOLVED_IMPORT"):
            self.assertIn(marker, catalog)
        for marker in ("schemaMatchedKinds", "schemaUnlistedKinds",
                       "schemaBeyondSnapshotKinds", "schemaSnapshotHints",
                       "KnowledgeOnnxSchemaCatalog.lookup"):
            self.assertIn(marker, probe)
        self.assertIn("result.schemaMatchedKinds", hub)
        self.assertIn("knowledge_models_container_onnx_schema_snapshot", hub)
        for locale in ("values", "values-ru"):
            labels = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_models_container_onnx_schema_snapshot", labels)

    def test_model_m1_onnx_local_functions_are_inspected_without_execution(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        probe = (folder / "KnowledgeModelContainerProbe.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        for marker in ("MAX_ONNX_LOCAL_FUNCTIONS = 128", "class FunctionKey",
                       "inspectOnnxLocalFunction", "matchedGraphFunctionNodes",
                       "undecodedLocalFunctions", "duplicateLocalFunctions",
                       "undecodedFunctionOverloads", "field == 25 && wire == 2"):
            self.assertIn(marker, probe)
        self.assertIn("result.matchedGraphFunctionNodes", hub)
        self.assertIn("knowledge_models_container_onnx_local_functions", hub)
        for locale in ("values", "values-ru"):
            labels = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_models_container_onnx_local_functions", labels)

    def test_model_m1_onnx_function_imports_are_bounded_review_hints(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        probe = (folder / "KnowledgeModelContainerProbe.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        for marker in ("MAX_ONNX_FUNCTION_IMPORTS = 2048",
                       "localFunctionBodyNodes", "localFunctionImportDeclarations",
                       "localFunctionImportVersionDifferences",
                       "localFunctionImportMissingModel",
                       "localFunctionImportAmbiguousModel",
                       "duplicateLocalFunctionImportDomains",
                       "invalidLocalFunctionImportVersions",
                       "FunctionProto.opset_import"):
            self.assertIn(marker, probe)
        self.assertIn("result.localFunctionImportVersionDifferences", hub)
        self.assertIn("knowledge_models_container_onnx_function_imports", hub)
        for locale in ("values", "values-ru"):
            labels = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_models_container_onnx_function_imports", labels)

    def test_model_m1_onnx_function_body_operator_names_are_bounded(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        probe = (folder / "KnowledgeModelContainerProbe.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        for marker in ("MAX_ONNX_FUNCTION_OPERATOR_KINDS = 128",
                       "inspectOnnxFunctionBodyNode",
                       "localFunctionOperatorKinds",
                       "undecodedLocalFunctionOperatorNodes",
                       "localFunctionCustomNodesMissingImport",
                       "localFunctionOperatorHints"):
            self.assertIn(marker, probe)
        for marker in ("result.localFunctionOperatorKinds",
                       "knowledge_models_container_onnx_function_operators"):
            self.assertIn(marker, hub)
        for locale in ("values", "values-ru"):
            labels = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_models_container_onnx_function_operators", labels)

    def test_model_m1_onnx_external_data_paths_are_not_opened(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        probe = (folder / "KnowledgeModelContainerProbe.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        for marker in ("MAX_ONNX_DENSE_INITIALIZERS",
                       "MAX_ONNX_EXTERNAL_ENTRIES",
                       "inspectOnnxInitializerExternalData",
                       "isLexicallyRelativeExternalPath",
                       "externalDataMissingLocations",
                       "externalDataUntrustedLocations",
                       "externalDataDuplicateLocations",
                       "sparseInitializersSkipped"):
            self.assertIn(marker, probe)
        self.assertIn("result.externalDataTensorsDeclared", hub)
        self.assertIn("knowledge_models_container_onnx_external_data", hub)
        for locale in ("values", "values-ru"):
            labels = {element.get("name") for element in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_models_container_onnx_external_data", labels)

    def test_stage18_relation_and_device_qa_are_visibly_discoverable(self):
        layout = ET.parse(ROOT / "res/layout/knowledge__activity.xml").getroot()
        java = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        for panel_id, child_ids in (
                ("knowledge_page_library", ("knowledge_library_relations",)),
                ("knowledge_page_processes", ("knowledge_process_jump_qa",
                                               "knowledge_process_qa_card", "knowledge_qa_run_all"))):
            panel = next(e for e in layout.iter() if e.get(ANDROID + "id")
                         == "@+id/" + panel_id)
            for child_id in child_ids:
                self.assertTrue(any(e.get(ANDROID + "id") == "@+id/" + child_id
                                    for e in panel.iter()), child_id)
        for name in ("knowledge_library_relations", "knowledge_process_jump_qa"):
            button = next(e for e in layout.iter() if e.get(ANDROID + "id")
                          == "@+id/" + name)
            self.assertEqual("48dp", button.get(ANDROID + "minHeight"))
        for signal in ("showLibraryRelationsPicker()", "showSemanticRelations(paths[which])",
                       "knowledge_process_jump_qa", "qaCard.getTop()"):
            self.assertIn(signal, java)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_library_relations", "knowledge_relations_choose_note",
                         "knowledge_relations_empty_page", "knowledge_process_jump_qa"):
                self.assertTrue(strings[name], f"{locale}: {name}")

    def test_all_python_bridge_protocols_are_accepted_by_java_transport(self):
        python = (ROOT / "python/ksys_android_bridge.py").read_text()
        java = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgePythonBridge.java").read_text()
        emitted = set(re.findall(r"dpksys\.[a-z0-9_]+\.v[0-9]+", python))
        allowed = set(re.findall(r'"(dpksys\.[a-z0-9_]+\.v[0-9]+)".equals\(protocol\)', java))
        self.assertEqual(emitted, allowed)

    def test_manual_version_review_has_source_and_journal_gates(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        dialog = (folder / "KnowledgeVersionReviewDialog.java").read_text()
        bridge = (folder / "KnowledgePythonBridge.java").read_text()
        layout = ET.parse(ROOT / "res/layout/knowledge__activity.xml").getroot()
        tools = next(e for e in layout.iter() if e.get(ANDROID + "id")
                     == "@+id/knowledge_decision_tools")
        self.assertEqual("48dp", tools.get(ANDROID + "minHeight"))
        menu = ET.parse(ROOT / "res/menu/knowledge_decision_tools.xml").getroot()
        self.assertEqual(1, sum(e.get(ANDROID + "id") == "@+id/knowledge_version_reviews"
                                for e in menu.iter()))
        for name in ("versionReviewDecisions", "previewVersionReview", "confirmVersionReview",
                     "previewVersionUnreview", "confirmVersionUnreview"):
            self.assertIn(name + "(", bridge)
            self.assertIn("KnowledgePythonBridge." + name + "(", dialog)
        self.assertIn("new KnowledgeVersionReviewDialog(this", hub)
        self.assertIn("new KnowledgeVersionReviewDialog(this", editor)
        self.assertIn("version_review_id", (folder / "KnowledgeRelationPresentation.java").read_text())
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_version_title", "knowledge_version_warning",
                         "knowledge_version_action", "knowledge_version_revoke_warning",
                         "knowledge_version_historical", "knowledge_version_limited"):
                self.assertTrue(strings[name], f"{locale}: {name}")

    def test_stage18_version_device_suite_has_isolated_transport(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        runner = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        transport = (folder / "KnowledgePythonBridge.java").read_text()
        python = (ROOT / "python/ksys_android_bridge.py").read_text()
        for marker in ("VERSION-18-SUITE", "checkSyntheticStage18Versions",
                       "getCacheDir().getCanonicalPath()", "selectedVaultUntouched=true"):
            self.assertIn(marker, runner)
        self.assertIn('"dpksys.stage18_version_selftest.v1".equals(protocol)', transport)
        self.assertIn('invoke(context, "stage18_version_selftest", cacheDir)', transport)
        for marker in ("def stage18_version_selftest(",
                       '"used_selected_vault": False',
                       '"requires_manual_ui_qa": True'):
            self.assertIn(marker, python)

    def test_relation_pair_detail_previews_both_sources_before_navigation(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        presentation = (folder / "KnowledgeRelationPresentation.java").read_text()
        bridge = (ROOT / "python/ksys_android_bridge.py").read_text()
        self.assertIn("showSemanticRelationDetail(relativePath, match, titles[position])", hub)
        self.assertIn("openIndexedNote(sourcePath)", hub)
        self.assertIn('openIndexedNote(relation.optString("path"))', hub)
        self.assertIn("KnowledgeRelationPresentation.relationComparison(", editor)
        self.assertIn("view -> setDockExpanded(false)", editor)
        self.assertIn('openRelatedNote(relation.optString("path"), selectedVault)', editor)
        self.assertIn("relationComparison(Context context, JSONObject relation, String sourcePath)",
                      presentation)
        self.assertIn('relation.optBoolean("source_excerpt_available")', presentation)
        self.assertIn('relation.optBoolean("other_excerpt_available")', presentation)
        self.assertIn('MAX_RELATION_PREVIEW_CHARS = 240', bridge)
        self.assertIn('MAX_RELATION_PREVIEW_FRAGMENTS = 200', bridge)
        self.assertIn('_annotate_relation_previews(con, relative_path', bridge)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_relation_preview_warning",
                         "knowledge_relation_preview_inspected",
                         "knowledge_relation_preview_other",
                         "knowledge_relation_open_inspected",
                         "knowledge_relation_open_other"):
                self.assertTrue(strings[name], f"{locale}: {name}")

    def test_indexed_cross_source_evidence_is_explicitly_unrated_and_navigable(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        presentation = (folder / "KnowledgeRelationPresentation.java").read_text()
        bridge = (ROOT / "python/ksys_android_bridge.py").read_text()
        self.assertIn('result.optJSONArray("evidence_groups")', hub)
        self.assertIn("showEvidenceDetail(group, sourcePath)", hub)
        self.assertIn("evidenceSourceActions(group, source, sourcePath)", hub)
        self.assertIn("(d, w) -> openIndexedNote(path)", hub)
        self.assertIn('context.optJSONArray("evidence_groups")', editor)
        self.assertIn('context.optBoolean("evidence_limited")', editor)
        self.assertIn("showContextEvidence(group, selectedVault, context.optString", editor)
        self.assertIn("openRelatedNote(selected.optString(\"path\"), selectedVault)", editor)
        self.assertIn("evidenceDisclosure(Context context, JSONObject group)", presentation)
        self.assertIn("evidenceSourceLabel(Context context, JSONObject source)", presentation)
        self.assertIn('context.optBoolean("evidence_checks_limited")', editor)
        self.assertIn('result.optBoolean("evidence_checks_limited")', hub)
        self.assertIn('source.optBoolean("repeated_excerpt")', presentation)
        self.assertIn('source.optBoolean("identical_document")', presentation)
        self.assertIn('group.optJSONArray("excerpt_families")', presentation)
        self.assertIn('group.optJSONArray("document_families")', presentation)
        self.assertIn('source.optString("excerpt_family")', presentation)
        self.assertIn('source.optString("document_family")', presentation)
        self.assertIn("evidenceFamilyDetails(Context context, JSONArray families, int label)",
                      presentation)
        self.assertIn('source.optString("reviewed_source_link_state")', presentation)
        self.assertIn('source.optString("reviewed_source_link_id")', presentation)
        self.assertIn('group.optInt("reviewed_source_links_current")', presentation)
        self.assertIn('result.optBoolean("source_lineage_limited")', hub)
        self.assertIn('context.optBoolean("source_lineage_limited")', editor)
        self.assertIn('"evidence_groups": matches["evidence_groups"]', bridge)
        self.assertIn('"evidence_checks_limited": evidence_checks_limited', bridge)
        self.assertIn("_verify_evidence_freshness(", bridge)
        self.assertIn('result.optBoolean("modal_checks_limited")', hub)
        self.assertIn('context.optBoolean("modal_checks_limited")', editor)
        self.assertIn('relation.optString("source_verification", "not_checked")', presentation)
        self.assertIn('relation.optString("other_verification", "not_checked")', presentation)
        self.assertIn('relation.optBoolean("live_source_pair")', presentation)
        self.assertIn('"modal_checks_limited": modal_checks_limited', bridge)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for key in ("knowledge_evidence_title", "knowledge_evidence_file_counts",
                        "knowledge_evidence_disclaimer", "knowledge_evidence_limited",
                        "knowledge_evidence_source_mixed", "knowledge_evidence_current",
                        "knowledge_evidence_stale", "knowledge_evidence_unavailable",
                        "knowledge_evidence_not_checked", "knowledge_evidence_checked_counts",
                        "knowledge_evidence_other_statuses", "knowledge_evidence_checks_limited",
                        "knowledge_evidence_repeated_excerpt", "knowledge_evidence_identical_document"):
                self.assertTrue(strings[key], f"{locale}: {key}")
            for key in ("knowledge_evidence_excerpt_diversity",
                        "knowledge_evidence_family_counts", "knowledge_evidence_source_family",
                        "knowledge_evidence_source_document_family",
                        "knowledge_evidence_repeated_family", "knowledge_evidence_duplicate_family",
                        "knowledge_evidence_family_members",
                        "knowledge_evidence_document_family_members"):
                self.assertTrue(strings[key], f"{locale}: {key}")
            for key in ("knowledge_source_lineage_evidence_counts",
                        "knowledge_source_lineage_evidence_current",
                        "knowledge_source_lineage_evidence_historical",
                        "knowledge_source_lineage_evidence_limited"):
                self.assertTrue(strings[key], f"{locale}: {key}")
            for key in ("knowledge_modal_checks_limited", "knowledge_modal_current_pair",
                        "knowledge_modal_historical_pair"):
                self.assertTrue(strings[key], f"{locale}: {key}")

    def test_manual_source_lineage_review_is_reversible_and_reachable(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        layout = ET.parse(ROOT / "res/layout/knowledge__activity.xml").getroot()
        tools = next(e for e in layout.iter() if e.get(ANDROID + "id")
                     == "@+id/knowledge_decision_tools")
        self.assertEqual("48dp", tools.get(ANDROID + "minHeight"))
        menu = ET.parse(ROOT / "res/menu/knowledge_decision_tools.xml").getroot()
        self.assertEqual(1, sum(e.get(ANDROID + "id") == "@+id/knowledge_source_lineage"
                                for e in menu.iter()))
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        bridge = (folder / "KnowledgePythonBridge.java").read_text()
        dialog = (folder / "KnowledgeSourceReviewDialog.java").read_text()
        self.assertIn("new KnowledgeSourceReviewDialog(this, notebook,", hub)
        self.assertIn("this.workspaceSession = session.workspace();", dialog)
        self.assertNotIn("captureLegacy(", dialog)
        self.assertNotIn("captureSelected(", dialog)
        self.assertIn("session.runWorkspace(workspaceSession, task::run)", dialog)
        self.assertNotIn("private final String workspace;", dialog)
        self.assertIn("chooseLineagePartner(group, sourcePath)", hub)
        self.assertIn('"current".equals(source.optString("verification"))', hub)
        self.assertIn("paths.get(index) : \"\"", hub)
        for name in ("sourceLineageDecisions", "previewSourceLink", "confirmSourceLink",
                     "previewSourceUnlink", "confirmSourceUnlink"):
            self.assertIn(name + "(", bridge)
            self.assertIn("KnowledgePythonBridge." + name + "(", dialog)
        for signal in ("source_sha256", "preview_token", "journal_head",
                       "requires_human_confirmation", "source_link", "source_unlink"):
            if signal == "requires_human_confirmation":
                self.assertIn(signal, (ROOT / "python/ksys_android_bridge.py").read_text())
            else:
                self.assertIn(signal, dialog)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_source_lineage_title", "knowledge_source_lineage_new",
                         "knowledge_source_lineage_history", "knowledge_source_lineage_reason",
                         "knowledge_source_lineage_preview", "knowledge_source_lineage_confirm",
                         "knowledge_source_lineage_revoke", "knowledge_source_lineage_revoke_warning",
                         "knowledge_source_lineage_error_detail",
                         "knowledge_source_lineage_choose_candidate",
                         "knowledge_source_lineage_manual_path",
                         "knowledge_source_lineage_historical_warning"):
                self.assertTrue(strings[name], f"{locale}: {name}")

    def test_manual_source_type_review_does_not_rate_truth(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        layout = ET.parse(ROOT / "res/layout/knowledge__activity.xml").getroot()
        tools = next(e for e in layout.iter() if e.get(ANDROID + "id")
                     == "@+id/knowledge_decision_tools")
        self.assertEqual("48dp", tools.get(ANDROID + "minHeight"))
        menu = ET.parse(ROOT / "res/menu/knowledge_decision_tools.xml").getroot()
        self.assertEqual(1, sum(e.get(ANDROID + "id") == "@+id/knowledge_source_assessment"
                                for e in menu.iter()))
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        dialog = (folder / "KnowledgeSourceAssessmentDialog.java").read_text()
        bridge = (folder / "KnowledgePythonBridge.java").read_text()
        python = (ROOT / "python/ksys_android_bridge.py").read_text()
        self.assertIn("new KnowledgeSourceAssessmentDialog(this, notebook,", hub)
        self.assertIn("this.workspaceSession = session.workspace();", dialog)
        self.assertNotIn("captureLegacy(", dialog)
        self.assertNotIn("captureSelected(", dialog)
        self.assertIn("session.runWorkspace(workspaceSession, task::run)", dialog)
        self.assertNotIn("private final String workspace;", dialog)
        for method in ("sourceAssessmentDecisions", "previewSourceAssessment",
                       "confirmSourceAssessment", "previewSourceUnassessment",
                       "confirmSourceUnassessment"):
            self.assertIn(method + "(", bridge)
            self.assertIn("KnowledgePythonBridge." + method + "(", dialog)
        for signal in ("source_sha256", "preview_token", "journal_head",
                       "source_assess", "source_unassess",
                       "KnowledgeDecisionReviewDialog.structuredPreview(activity,"):
            self.assertIn(signal, dialog)
        shared = (folder / "KnowledgeDecisionReviewDialog.java").read_text()
        body = shared.split("static ScrollView structuredPreview(", 1)[1].split(
            "private static int[] changedRanges(", 1)[0]
        self.assertIn("setTextIsSelectable(true)", body)
        self.assertIn('"changes_claim_authority": False', python)
        self.assertIn('"reliability_score": None', python)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for key in ("knowledge_source_assessment_title",
                        "knowledge_source_assessment_primary",
                        "knowledge_source_assessment_secondary",
                        "knowledge_source_assessment_republication",
                        "knowledge_source_assessment_unclassified",
                        "knowledge_source_assessment_preview_warning",
                        "knowledge_source_assessment_revoke_warning",
                        "knowledge_source_assessment_history",
                        "knowledge_source_assessment_error_detail"):
                self.assertTrue(strings[key], f"{locale}: {key}")

    def test_manual_source_type_is_disclosed_beside_evidence(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        presentation = (folder / "KnowledgeRelationPresentation.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        bridge = (ROOT / "python/ksys_android_bridge.py").read_text()
        self.assertIn("sourceAssessmentLabel(context, group)", presentation)
        self.assertIn("sourceAssessmentLabel(context, source)", presentation)
        self.assertIn("source_assessment_current_files", presentation)
        self.assertIn("source_assessment_historical_files", presentation)
        self.assertIn('"source_assessment_limited"', hub)
        self.assertIn('"source_assessment_limited"', editor)
        self.assertIn("_annotate_source_assessments(", bridge)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for key in ("knowledge_source_assessment_evidence_inspected",
                        "knowledge_source_assessment_evidence_counts",
                        "knowledge_source_assessment_evidence_current",
                        "knowledge_source_assessment_evidence_historical",
                        "knowledge_source_assessment_evidence_limited"):
                self.assertTrue(strings[key], f"{locale}: {key}")

    def test_source_type_review_prefills_only_current_evidence_path(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        dialog = (folder / "KnowledgeSourceAssessmentDialog.java").read_text()
        self.assertIn("evidenceSourceActions(group, null, sourcePath)", hub)
        self.assertIn("sources.optJSONObject(selected - 1)", hub)
        self.assertIn('if (!"current".equals(verification))', hub)
        self.assertIn("if (alreadyReviewed) dialog.showReviewed(path)", hub)
        self.assertIn("else dialog.showNew(path)", hub)
        self.assertIn("void showNew(final String initialPath)", dialog)
        self.assertIn("chooseKind(initialPath)", dialog)
        self.assertIn("path.setText(initialPath)", dialog)
        # UI prefill is not an approval bypass: its preview invokes the
        # existing live source/hash and journal verification bridge.
        self.assertIn("KnowledgePythonBridge.previewSourceAssessment", dialog)

    def test_exact_bounded_excerpts_are_disclosed_before_source_actions(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        presentation = (folder / "KnowledgeRelationPresentation.java").read_text()
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        index = (Path(__file__).resolve().parents[1] / "ksys/importer/relations.py").read_text()
        self.assertIn("evidenceExcerptComparison(Context context, JSONObject group", presentation)
        self.assertIn('group.optString("source_excerpt"', presentation)
        self.assertIn('selected.optString("excerpt"', presentation)
        self.assertIn("R.string.knowledge_evidence_comparison_warning", presentation)
        self.assertIn("evidenceExcerptComparison(\n                        this, group, selected, sourcePath)", hub)
        self.assertIn("showContextEvidenceComparison(group, item, sourcePath, selectedVault)", editor)
        self.assertIn("KnowledgeRelationPresentation.evidenceExcerptComparison(", editor)
        self.assertIn("MAX_EVIDENCE_EXCERPT_CHARS = 240", index)
        self.assertIn("f.doc=a.doc", index)
        self.assertIn("substr(f.plain, 1, ?)", index)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_evidence_comparison_warning",
                         "knowledge_evidence_comparison_inspected",
                         "knowledge_evidence_comparison_selected",
                         "knowledge_evidence_comparison_missing",
                         "knowledge_evidence_comparison_truncated"):
                self.assertTrue(strings[name], f"{locale}: {name}")

    def test_modal_contrasts_are_separate_from_asserted_conflict_ui(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        presentation = (folder / "KnowledgeRelationPresentation.java").read_text()
        bridge = (ROOT / "python/ksys_android_bridge.py").read_text()
        schema = (Path(__file__).resolve().parents[1] / "ksys/store/db.py").read_text()
        for view in (hub, editor):
            self.assertIn('"modal_contrast".equals(kind)', view)
            self.assertIn('"modal_search_limited"', view)
            self.assertIn("R.string.knowledge_possible_modal_contrast", view)
        self.assertIn('"modal_contrast".equals(relation.optString("kind"))', presentation)
        self.assertIn("R.string.knowledge_modal_opposing_info", presentation)
        self.assertIn('"modal_search_limited": modal_limited', bridge)
        self.assertIn("CREATE TABLE IF NOT EXISTS candidate_modal_atoms", schema)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_possible_modal_contrast", "knowledge_modal_source",
                         "knowledge_modal_other", "knowledge_modal_asserted",
                         "knowledge_modal_possible", "knowledge_modal_usually",
                         "knowledge_modal_claim", "knowledge_modal_hypothesis",
                         "knowledge_modal_opposing_info", "knowledge_modal_limited"):
                self.assertTrue(strings[name], f"{locale}: {name}")

    def test_existing_source_review_opens_exact_active_decision_for_withdrawal(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        dialog = (folder / "KnowledgeSourceAssessmentDialog.java").read_text()
        self.assertIn("void showReviewed(final String exactPath)", dialog)
        self.assertIn('exactPath.equals(record.optString("path"))', dialog)
        self.assertIn("showActive(record)", dialog)
        self.assertIn("KnowledgePythonBridge.sourceAssessmentDecisions", dialog)
        self.assertIn("KnowledgePythonBridge.previewSourceUnassessment", dialog)
        self.assertIn("KnowledgePythonBridge.confirmSourceUnassessment", dialog)
        self.assertIn("show();", dialog)  # Stale evidence gracefully reopens menu.

    def test_manual_entity_review_exposes_live_sources_confirmation_and_revocation(self):
        layout = ET.parse(ROOT / "res/layout/knowledge__activity.xml").getroot()
        tools = next(e for e in layout.iter() if e.get(ANDROID + "id")
                     == "@+id/knowledge_decision_tools")
        self.assertEqual("48dp", tools.get(ANDROID + "minHeight"))
        menu = ET.parse(ROOT / "res/menu/knowledge_decision_tools.xml").getroot()
        self.assertEqual(1, sum(e.get(ANDROID + "id") == "@+id/knowledge_entity_matching"
                                for e in menu.iter()))
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        dialog = (folder / "KnowledgeEntityReviewDialog.java").read_text()
        bridge = (folder / "KnowledgePythonBridge.java").read_text()
        self.assertIn("new KnowledgeEntityReviewDialog(this, notebook,", hub)
        self.assertIn("this.workspaceSession = session.workspace();", dialog)
        self.assertNotIn("captureLegacy(", dialog)
        self.assertNotIn("captureSelected(", dialog)
        self.assertIn("session.runWorkspace(workspaceSession, task::run)", dialog)
        self.assertNotIn("private final String workspace;", dialog)
        for name in ("entityAliasWorkspace", "previewEntityAlias", "confirmEntityAlias",
                     "entityAliasDecisions", "previewEntityUnalias", "confirmEntityUnalias"):
            self.assertIn(name + "(", bridge)
            self.assertIn("KnowledgePythonBridge." + name + "(", dialog)
        for name in ("source_sha256", "fragment_id", "preview_token", "journal_head",
                     "openNote.accept", "knowledge_entity_revoke_warning"):
            self.assertIn(name, dialog)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_entity_matching", "knowledge_entity_source_a",
                         "knowledge_entity_source_b", "knowledge_entity_confirm_warning",
                         "knowledge_entity_revoke_warning", "knowledge_entity_saved"):
                self.assertTrue(strings[name], f"{locale}: {name}")

    def test_temporal_overlap_hints_have_distinct_labels_and_both_intervals(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        presentation = (folder / "KnowledgeRelationPresentation.java").read_text()
        self.assertIn('"temporal_overlap".equals(kind)', hub)
        self.assertIn('"temporal_overlap".equals(kind)', editor)
        self.assertIn('relation.optJSONObject("other_interval")', presentation)
        self.assertIn('relation.optJSONObject("overlap_interval")', presentation)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for key in ("knowledge_possible_temporal_overlap",
                        "knowledge_relation_other_interval",
                        "knowledge_relation_overlap_interval"):
                self.assertTrue(strings[key], f"{locale}: {key}")

    def test_time_separation_hints_show_order_gap_and_anti_conflict_warning(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        presentation = (folder / "KnowledgeRelationPresentation.java").read_text()
        self.assertIn('"temporal_separation".equals(kind)', hub)
        self.assertIn('"temporal_separation".equals(kind)', editor)
        self.assertIn('"temporal_separation".equals(relation.optString("kind"))', presentation)
        self.assertIn('relation.optInt("gap_days")', presentation)
        self.assertIn('relation.optString("relative_order")', presentation)
        self.assertIn('relation.optString("version_review")', presentation)
        self.assertIn('relation.optBoolean("earlier_negated")', presentation)
        self.assertIn('relation.optBoolean("later_negated")', presentation)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_possible_temporal_separation",
                         "knowledge_relation_source_earlier",
                         "knowledge_relation_other_earlier",
                         "knowledge_relation_gap_days",
                         "knowledge_relation_version_review",
                         "knowledge_relation_earlier_polarity",
                         "knowledge_relation_later_polarity",
                         "knowledge_relation_negative",
                         "knowledge_relation_positive",
                         "knowledge_relation_temporal_separation_warning"):
                self.assertTrue(strings[name], f"{locale}: {name}")

    def test_incomplete_temporal_bounds_are_labeled_in_both_surfaces(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        for activity in ("KnowledgeHubActivity.java", "KnowledgeDocumentActivity.java"):
            self.assertIn('"temporal_uncertainty".equals(kind)',
                          (folder / activity).read_text())
        presentation = (folder / "KnowledgeRelationPresentation.java").read_text()
        self.assertIn('"temporal_uncertainty".equals(relation.optString("kind"))',
                      presentation)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertTrue(strings["knowledge_possible_temporal_uncertainty"])
            self.assertTrue(strings["knowledge_relation_temporal_uncertainty_warning"])

    def test_temporal_hints_show_per_file_sha_and_shared_limit_in_both_surfaces(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        presentation = (folder / "KnowledgeRelationPresentation.java").read_text()
        bridge = (ROOT / "python/ksys_android_bridge.py").read_text()
        self.assertIn('result.optBoolean("temporal_checks_limited")', hub)
        self.assertIn('context.optBoolean("temporal_checks_limited")', editor)
        self.assertIn('"temporal_checks_limited": temporal_checks_limited', bridge)
        self.assertIn('relation.optString("source_verification", "not_checked")', presentation)
        self.assertIn('relation.optString("other_verification", "not_checked")', presentation)
        self.assertIn('relation.optBoolean("live_source_pair")', presentation)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_temporal_source_sha", "knowledge_temporal_other_sha",
                         "knowledge_temporal_current_pair", "knowledge_temporal_historical_pair",
                         "knowledge_temporal_checks_limited"):
                self.assertTrue(strings[name], f"{locale}: {name}")

    def test_exact_and_alias_hints_show_live_sha_and_unapproved_disclaimer(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        presentation = (folder / "KnowledgeRelationPresentation.java").read_text()
        bridge = (ROOT / "python/ksys_android_bridge.py").read_text()
        self.assertIn('result.optBoolean("relation_checks_limited")', hub)
        self.assertIn('context.optBoolean("relation_checks_limited")', editor)
        self.assertIn('"relation_checks_limited": relation_checks_limited', bridge)
        self.assertIn('"possible_agreement".equals(relation.optString("kind"))', presentation)
        self.assertIn('"possible_conflict".equals(relation.optString("kind"))', presentation)
        self.assertIn('"alias_candidate".equals(relation.optString("kind"))', presentation)
        self.assertIn('R.string.knowledge_relation_source_sha', presentation)
        self.assertIn('R.string.knowledge_relation_other_sha', presentation)
        self.assertIn('R.string.knowledge_relation_historical_pair', presentation)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_relation_source_sha", "knowledge_relation_other_sha",
                         "knowledge_relation_current_pair", "knowledge_relation_historical_pair",
                         "knowledge_relation_checks_limited"):
                self.assertTrue(strings[name], f"{locale}: {name}")

    def test_approved_alias_candidates_have_distinct_labels_and_provenance(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        presentation = (folder / "KnowledgeRelationPresentation.java").read_text()
        self.assertIn('"alias_candidate".equals(kind)', hub)
        self.assertIn('"alias_candidate".equals(kind)', editor)
        self.assertIn('relation.optJSONObject("alias_evidence")', presentation)
        self.assertIn('evidence.optJSONArray("journal_ids")', presentation)
        self.assertIn('result.optBoolean("alias_search_limited")', hub)
        self.assertIn('context.optBoolean("alias_search_limited")', editor)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_possible_alias", "knowledge_relation_alias_source",
                         "knowledge_relation_alias_decisions", "knowledge_alias_search_limited"):
                self.assertTrue(strings[name], f"{locale}: {name}")

    def test_journal_export_prepares_before_saf_and_verifies_destination(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        prepare = hub[hub.index("private void prepareJournalExport("):
                      hub.index("private void requestJournalImport(")]
        self.assertLess(prepare.index("KnowledgePythonBridge.journalExportInfo("),
                        prepare.index("KnowledgeJournalCrypto.encrypt("))
        self.assertLess(prepare.index("KnowledgeJournalCrypto.encrypt("),
                        prepare.index("startActivityForResult(intent, REQUEST_EXPORT_JOURNAL)"))
        self.assertIn("journal.length() == 0L", prepare)
        self.assertIn("KnowledgeJournalExportWriter.writeAndVerify(", hub)
        self.assertIn('openOutputStream(destination, "wt")', hub)
        self.assertIn("openInputStream(destination)", hub)
        self.assertNotIn("pendingExportPassword", hub)
        self.assertTrue((ROOT.parent / "test/java/net/gsantner/markor/knowledge/"
                         "KnowledgeJournalExportWriterTest.java").exists())
        runner = (folder / "KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn('step("BACKUP-WRITE-01", this::checkSyntheticBackupWriter)', runner)
        for locale in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertTrue(strings["knowledge_backup_export_empty"])
            self.assertTrue(strings["knowledge_backup_export_incomplete"])

    def test_stage22_first_open_guide_is_private_and_accessible(self):
        layout = ET.parse(ROOT / "res/layout/knowledge__activity.xml").getroot()
        buttons = [element for element in layout.iter()
                   if element.get(ANDROID + "id") == "@+id/knowledge_open_guide"]
        self.assertEqual(1, len(buttons))
        self.assertEqual("@string/knowledge_guide_open", buttons[0].get(ANDROID + "text"))
        self.assertEqual("48dp", buttons[0].get(ANDROID + "minHeight"))
        guide = ET.parse(ROOT / "res/layout/knowledge__guide.xml").getroot()
        self.assertEqual("ScrollView", guide.tag)
        headings = [e.get(ANDROID + "text") for e in guide.iter()
                    if e.get(ANDROID + "accessibilityHeading") == "true"]
        self.assertEqual([f"@string/knowledge_guide_{section}_title" for section in
                          ("markdown", "interpretation", "claim", "fact", "inference")], headings)
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        for needle in ("GUIDE_SEEN", "MODE_PRIVATE", "savedInstanceState == null",
                       "showKnowledgeGuide()", "MaterialAlertDialogBuilder(this)",
                       "R.layout.knowledge__guide"):
            self.assertIn(needle, hub)
        for folder in ("values", "values-ru"):
            strings = {e.get("name"): e.text or "" for e in ET.parse(
                ROOT / f"res/{folder}/knowledge_strings.xml").getroot()}
            for item in ("markdown", "interpretation", "claim", "fact", "inference"):
                self.assertTrue(strings[f"knowledge_guide_{item}_title"])
                self.assertTrue(strings[f"knowledge_guide_{item}_body"])
            self.assertIn("journal" if folder == "values" else "журнал",
                          strings["knowledge_guide_privacy"].lower())

    def test_decision_detail_accessibility_and_reduced_motion(self):
        layout = ET.parse(ROOT / "res/layout/knowledge__activity.xml").getroot()
        for name in ("knowledge_library_previous", "knowledge_library_next",
                     "knowledge_decisions_previous", "knowledge_decisions_next",
                     "knowledge_decisions_batch"):
            element = next(e for e in layout.iter()
                           if e.get(ANDROID + "id") == "@+id/" + name)
            self.assertEqual("48dp", element.get(ANDROID + "minHeight"), name)
        for name in ("knowledge_library_page_number", "knowledge_decisions_page_number"):
            element = next(e for e in layout.iter()
                           if e.get(ANDROID + "id") == "@+id/" + name)
            self.assertEqual("polite", element.get(ANDROID + "accessibilityLiveRegion"))
        detail = ET.parse(ROOT / "res/layout/knowledge__decision_detail.xml").getroot()
        self.assertTrue(any(e.get(ANDROID + "accessibilityHeading") == "true"
                            for e in detail.iter()))
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        self.assertIn("ViewCompat.setAccessibilityPaneTitle", hub)
        self.assertNotIn("smoothScrollToPosition", hub)

    def test_android_navigation_and_unsaved_source_guards_have_executable_checks(self):
        source = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (source / "KnowledgeHubActivity.java").read_text()
        editor = (source / "KnowledgeDocumentActivity.java").read_text()
        runner = (source / "KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn("workspaceNavigation.backAction()", hub)
        self.assertIn("workspaceNavigation.openDecisionDetail()", hub)
        self.assertIn("workspaceNavigation.closeDecisionDetail()", hub)
        self.assertIn("KnowledgeEditorReviewGuard.matchesSavedSource", editor)
        self.assertIn('step("UI-STATE-22", this::checkSyntheticWorkspaceNavigation)', runner)
        self.assertIn('report.add("SKIP", "EDITOR-22-UI"', runner)
        unit = ROOT.parent / "test/java/net/gsantner/markor/knowledge"
        for name in ("KnowledgeWorkspaceNavigationTest.java", "KnowledgeEditorReviewGuardTest.java"):
            self.assertTrue((unit / name).exists(), name)

    def test_stage22_process_timeline_only_persists_known_status_codes(self):
        layout = ET.parse(ROOT / "res/layout/knowledge__activity.xml").getroot()
        processes = next(e for e in layout.iter()
                         if e.get(ANDROID + "id") == "@+id/knowledge_page_processes")
        self.assertTrue(any(e.get(ANDROID + "id") == "@+id/knowledge_process_history"
                            for e in processes.iter()))
        model = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeProcessHistory.java").read_text()
        self.assertIn("MAX_EVENTS = 32", model)
        self.assertIn("Operation.valueOf", model)
        self.assertIn("Outcome.valueOf", model)
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        self.assertIn("MODE_PRIVATE", hub)
        self.assertIn("recordProcessEvent(KnowledgeProcessHistory.Operation", hub)
        runner = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDeviceQaRunner.java").read_text()
        self.assertIn('step("UI-HISTORY-22", this::checkSyntheticProcessHistory)', runner)
        unit = ROOT.parent / "test/java/net/gsantner/markor/knowledge"
        self.assertTrue((unit / "KnowledgeProcessHistoryTest.java").exists())

    def test_stage22_context_dock_a11y_and_final_consolidated_qa_contract(self):
        layout = ET.parse(ROOT / "res/layout/knowledge__document_activity.xml").getroot()
        headings = {e.get(ANDROID + "text") for e in layout.iter()
                    if e.get(ANDROID + "accessibilityHeading") == "true"}
        self.assertTrue({"@string/knowledge_editor_context_accepted",
                         "@string/knowledge_editor_context_relations"} <= headings)
        document = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDocumentActivity.java").read_text()
        self.assertIn("item.setContentDescription", document)
        self.assertIn("item.setMinHeight", document)
        self.assertIn("ViewCompat.setAccessibilityPaneTitle(detail", document)
        self.assertIn("ViewCompat.setAccessibilityPaneTitle(list", document)
        qa = ROOT.parents[4] / "docs/ANDROID_DEVICE_QA_STAGE22.md"
        # ROOT = repo/third_party/markor/app/src/main, so 4 parents up is repo.
        self.assertTrue(qa.exists())
        checklist = qa.read_text()
        for code in ("UI-STATE-22", "UI-HISTORY-22", "EDITOR-22-UI", "QA-52–74"):
            self.assertIn(code, checklist)

    def test_all_existing_actions_remain_available_and_unique(self):
        layout = ET.parse(ROOT / "res/layout/knowledge__activity.xml").getroot()
        query_menu = ET.parse(ROOT / "res/menu/knowledge_library_query.xml").getroot()
        journal_menu = ET.parse(ROOT / "res/menu/knowledge_journal_tools.xml").getroot()
        observed = [element.get(ANDROID + "id", "") for root in (layout, query_menu, journal_menu)
                    for element in root.iter()]
        required = (
            "knowledge_root", "knowledge_status", "knowledge_refresh", "knowledge_filter",
            "knowledge_list", "knowledge_progress", "knowledge_ask", "knowledge_llm_ask",
            "knowledge_qa_run_all",
            "knowledge_qa_progress",
            "knowledge_qa_status", "knowledge_embedding_build", "knowledge_semantic_search",
            "knowledge_full_audit", "knowledge_bulk_analyze", "knowledge_bulk_review",
            "knowledge_decisions_list", "knowledge_bulk_status", "knowledge_bulk_auto",
            "knowledge_background_auto", "knowledge_background_now",
            "knowledge_background_notifications", "knowledge_background_status",
            "knowledge_backup_export", "knowledge_backup_import", "knowledge_diagnostics",
        )
        for name in required:
            self.assertEqual(1, observed.count("@+id/" + name), name)

    def test_data_and_update_routes_are_direct_and_guarded(self):
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        menu = ET.parse(ROOT / "res/menu/knowledge_journal_tools.xml").getroot()
        routes = {
            "knowledge_data_settings_transfer": "KnowledgeSettingsTransferActivity",
            "knowledge_data_full_migration": "KnowledgeMigrationActivity",
            "knowledge_data_updates": "KnowledgeAppUpdateActivity",
        }
        items = [item.get(ANDROID + "id") for item in menu.iter("item")]
        handler = hub.split("private void showJournalTools(", 1)[1].split(
            "private void showWorkspacePage(", 1)[0]
        self.assertLess(handler.index("if (isAppAccessLocked()) return true;"),
                        handler.index("final int id"))
        for key, target in routes.items():
            self.assertEqual(1, items.count("@+id/" + key))
            self.assertIn("id == R.id." + key, handler)
            self.assertIn("new Intent(this, " + target + ".class)", handler)
        journal_routes = {
            "knowledge_backup_export": "requestJournalExport()",
            "knowledge_backup_import": "requestJournalImport()",
            "knowledge_backup_recovery": "requestJournalRecovery()",
            "knowledge_daily_backup": "showDailyBackup()",
        }
        for key, action in journal_routes.items():
            self.assertEqual(1, items.count("@+id/" + key))
            self.assertIn("id == R.id." + key, handler)
            self.assertIn(action, handler)
        self.assertCountEqual(
            ["@+id/" + key for key in (*routes, *journal_routes)], items)
        daily = hub.split("private void showDailyBackup()", 1)[1].split(
            "private void showDailyBackupDialog(", 1)[0]
        self.assertIn("!modelManagerForeground || !journalTransferCurrent(", daily)
        self.assertIn("KnowledgeDailyBackup.stop(this, grant)", daily)
        self.assertIn("KnowledgeDailyBackup.now(this, grant)", daily)

    def test_navigation_separates_library_decisions_processes_and_settings(self):
        layout = ET.parse(ROOT / "res/layout/knowledge__activity.xml").getroot()
        menu = ET.parse(ROOT / "res/menu/knowledge_navigation.xml").getroot()
        expected = ["knowledge_nav_library", "knowledge_nav_decisions",
                    "knowledge_nav_processes", "knowledge_nav_manage"]
        actual = [e.get(ANDROID + "id", "").removeprefix("@+id/") for e in menu]
        self.assertEqual(expected, actual)
        expected_ownership = {
            "knowledge_page_library": ("knowledge_list", "knowledge_filter"),
            "knowledge_page_decisions": ("knowledge_decision_categories",
                                         "knowledge_decisions_list", "knowledge_decisions_filter",
                                         "knowledge_decisions_batch"),
            "knowledge_page_processes": ("knowledge_qa_run_all",
                                         "knowledge_bulk_analyze",
                                         "knowledge_embedding_build", "knowledge_full_audit",
                                         "knowledge_diagnostics", "knowledge_background_now"),
            "knowledge_page_manage": ("knowledge_journal_tools", "knowledge_bulk_auto",
                                      "knowledge_background_auto", "knowledge_background_notifications"),
        }
        for panel_id, children in expected_ownership.items():
            panel = next(element for element in layout.iter()
                         if element.get(ANDROID + "id") == "@+id/" + panel_id)
            ids = {element.get(ANDROID + "id", "") for element in panel.iter()}
            for child_id in children:
                self.assertIn("@+id/" + child_id, ids)

    def test_dedicated_material_theme_and_localized_navigation(self):
        manifest = ET.parse(ROOT / "AndroidManifest.xml").getroot()
        activity = next(a for a in manifest.iter("activity")
                        if a.get(ANDROID + "name", "").endswith("KnowledgeHubActivity"))
        self.assertEqual("@style/Theme.Dpks.Knowledge", activity.get(ANDROID + "theme"))
        themes = ET.parse(ROOT / "res/values/knowledge_styles.xml").getroot()
        self.assertTrue(any(e.get("name") == "Theme.Dpks.Knowledge"
                            and "Material3" in e.get("parent", "") for e in themes))
        for folder in ("values", "values-ru"):
            strings = ET.parse(ROOT / f"res/{folder}/knowledge_strings.xml").getroot()
            names = {element.get("name") for element in strings}
            for name in ("knowledge_page_library", "knowledge_page_processes",
                         "knowledge_page_decisions", "knowledge_page_manage",
                         "knowledge_manage_backup_warning"):
                self.assertIn(name, names)

    def test_one_button_qa_includes_all_synthetic_suites_and_copies_report(self):
        layout = ET.parse(ROOT / "res/layout/knowledge__activity.xml").getroot()
        qa_card = next(x for x in layout.iter()
                       if x.get(ANDROID + "id") == "@+id/knowledge_process_qa_card")
        qa_buttons = [x for x in qa_card.iter()
                      if x.get(ANDROID + "id", "").startswith("@+id/knowledge_qa_")
                      and x.tag.endswith("MaterialButton")]
        self.assertEqual(1, len(qa_buttons))
        self.assertEqual("@+id/knowledge_qa_run_all", qa_buttons[0].get(ANDROID + "id"))
        self.assertEqual("@string/knowledge_qa_run_all", qa_buttons[0].get(ANDROID + "text"))
        self.assertEqual("48dp", qa_buttons[0].get(ANDROID + "minHeight"))
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        runner = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDeviceQaRunner.java").read_text()
        transport = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgePythonBridge.java").read_text()
        python = (ROOT / "python/ksys_android_bridge.py").read_text()
        for marker in ("qaRunButton.setOnClickListener", "runDeviceQa()",
                       "KnowledgeDeviceQaRunner.unified(",
                       "() -> qaCancellationRequested",
                       "|| Thread.currentThread().isInterrupted()).run()",
                       "qaRunButton.setEnabled(false)", "qaRunButton.setEnabled(true)",
                       "qaRunButton.setText(", "copyDeviceQaReport(report)"):
            self.assertIn(marker, hub)
        self.assertNotIn("runningDeviceQa.cancel(true)", hub)
        self.assertIn('"[FAIL] RUNNER-UNEXPECTED: exception="', hub)
        self.assertIn("final boolean copied = copyDeviceQaReport(report)", hub)
        self.assertIn("qaStatus.setText(!copied ?", hub)
        for marker in ("public static KnowledgeDeviceQaRunner unified(",
                       "true, true, true", '"STRESS-20K"', "runEditorChecks();",
                       "checkSyntheticStage22Editor", "stage22EditorSelfTest(context,",
                       "getCacheDir().getCanonicalPath()", '"EDITOR-22-UI"',
                       '"MODEL-STORE-M1"', "checkSyntheticModelShelf()",
                       '"MODEL-RESUME-M1"', "checkSyntheticModelResume()",
                       '"MODEL-STORAGE-M1"', "checkSyntheticModelStorageReserve()",
                       '"MODEL-STREAM-M1"', "checkSyntheticModelStreamStall()",
                       "new KnowledgeModelFiles(shelfDirectory)",
                       "directory -> simulatedFree", "realSpaceUntouched=true",
                       "new ByteArrayInputStream(fakeWeights)",
                       "shelf.resumeBytes(sha, filename) != 20",
                       "shelf.importResumed(",
                       "Arrays.copyOfRange(fakeWeights, 20, 64)",
                       "shelf.resumeBytes(wrongSha, \"qa-wrong.gguf\") != 0",
                       '"SHA_MISMATCH"', '"INVALID_MODEL_BYTES"',
                       "shelf.delete(embedding)", "shelf.delete(reranker)",
                       "removeSandbox(sandbox)",
                       '"MODEL-INSTALL"', '"ONNX-REAL"',
                       "selectedVaultUntouched=true"):
            self.assertIn(marker, runner)
        self.assertIn('"stage22_editor_selftest"', transport)
        resume_jvm = (ROOT.parent / "test/java/net/gsantner/markor/knowledge/"
                      "KnowledgeModelFilesTest.java").read_text()
        self.assertIn("interruptedTrustedTransferResumesAndWrongDigestRemovesCheckpoint",
                      resume_jvm)
        self.assertIn("Arrays.copyOfRange(bytes, 20, bytes.length)", resume_jvm)
        # Preview #17: Python emitted this protocol correctly, but Java's
        # shared allowlist rejected it before ten per-check results appeared.
        self.assertIn('"dpksys.stage22_editor_selftest.v1".equals(protocol)', transport)
        self.assertIn('isSupportedProtocol(protocol)', transport)
        self.assertIn('if (!isSupportedProtocol(protocol))', transport)
        for marker in ("def stage22_editor_selftest(", "tempfile.TemporaryDirectory",
                       '"used_selected_vault": False', '"requires_manual_ui_qa": True'):
            self.assertIn(marker, python)
        for folder in ("values", "values-ru"):
            names = {e.get("name") for e in ET.parse(
                ROOT / f"res/{folder}/knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_qa_run_all", "knowledge_qa_auto_scope",
                             "knowledge_qa_cancelled"} <= names)
            self.assertFalse({"knowledge_qa_quick", "knowledge_qa_stress",
                              "knowledge_qa_editor"} & names)

    def test_model_transfer_failures_copy_redacted_diagnostic_without_new_buttons(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        hub = (folder / "KnowledgeHubActivity.java").read_text()
        diagnostic = (folder / "KnowledgeModelTransferDiagnostic.java").read_text()
        jvm = (ROOT.parent / "test/java/net/gsantner/markor/knowledge/"
               "KnowledgeModelTransferDiagnosticTest.java").read_text()
        for marker in ("Operation.SAF_IMPORT", "Operation.HTTPS_DOWNLOAD",
                       "reportModelTransferFailure(", "copyModelTransferDiagnostic(report)",
                       "ClipData.newPlainText(\"DPKS model transfer\", report)",
                       "knowledge_models_transfer_failure_code"):
            self.assertIn(marker, hub)
        for marker in ('"SHA_MISMATCH"', '"STORAGE_FULL"', '"HTTP_403"',
                       '"SOURCE_UNAVAILABLE"', '"ACCESS_DENIED"',
                       "exception message or note content included."):
            self.assertIn(marker, diagnostic + jvm)
        self.assertIn("assertFalse(report.contains(secret))", jvm)
        for folder in ("values", "values-ru"):
            names = {e.get("name") for e in ET.parse(
                ROOT / f"res/{folder}/knowledge_strings.xml").getroot()}
            self.assertTrue({"knowledge_models_transfer_failure_code",
                             "knowledge_models_transfer_report_copied",
                             "knowledge_models_transfer_report_title"} <= names)

    def test_model_transfer_reserves_storage_before_http_or_disk_write(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        files = (folder / "KnowledgeModelFiles.java").read_text()
        download = (folder / "KnowledgeModelDownload.java").read_text()
        jvm_files = (ROOT.parent / "test/java/net/gsantner/markor/knowledge/"
                     "KnowledgeModelFilesTest.java").read_text()
        jvm_download = (ROOT.parent / "test/java/net/gsantner/markor/knowledge/"
                        "KnowledgeModelDownloadTest.java").read_text()
        for marker in ("synchronized void requireAdditionalCapacity(",
                       "usable < MIN_FREE_BYTES || newBytes > usable - MIN_FREE_BYTES",
                       "requireAdditionalCapacity(0)", "requireAdditionalCapacity(count)"):
            self.assertIn(marker, files)
        self.assertEqual(2, files.count("requireAdditionalCapacity(count);"))
        self.assertIn("files.requireAdditionalCapacity(responseBytes)", download)
        self.assertIn("unknownSizeImportChecksReserveBeforeEveryChunk", jvm_files)
        self.assertIn("capacityGateRejectsAnnouncedOverflowWithoutWriting", jvm_files)
        self.assertIn("oversizedDeclaredDownloadIsRefusedBeforeOpeningBody", jvm_download)
        self.assertIn("lowSpaceResumedTransferKeepsTrustedCheckpointWithoutReadingBody",
                      jvm_download)

    def test_model_file_stream_stalls_are_bounded_and_redacted(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        files = (folder / "KnowledgeModelFiles.java").read_text()
        diagnosis = (folder / "KnowledgeModelTransferDiagnostic.java").read_text()
        jvm_files = (ROOT.parent / "test/java/net/gsantner/markor/knowledge/"
                     "KnowledgeModelFilesTest.java").read_text()
        for marker in ("MAX_ZERO_READS = 32", "if (++zeroReads >= MAX_ZERO_READS)",
                       'throw new IOException("Model stream stalled")'):
            self.assertIn(marker, files)
        self.assertEqual(3, files.count("if (++zeroReads >= MAX_ZERO_READS)"))
        self.assertIn('return "STREAM_STALLED"', diagnosis)
        for marker in ("repeatedZeroReadsCannotSpinForeverOrRegisterModels",
                       "transientZeroReadsDoNotRejectValidModelBytes"):
            self.assertIn(marker, jvm_files)

    def test_full_screen_decision_review_has_separate_source_and_knowledge_sections(self):
        root = ET.parse(ROOT / "res/layout/knowledge__decision_detail.xml").getroot()
        ids = [e.get(ANDROID + "id", "") for e in root.iter()]
        for name in ("knowledge_decision_detail_screen", "knowledge_decision_detail_source",
                     "knowledge_decision_detail_interpretation", "knowledge_decision_detail_formal",
                     "knowledge_decision_detail_provenance", "knowledge_decision_detail_conflicts",
                     "knowledge_decision_detail_history", "knowledge_decision_review_action",
                     "knowledge_decision_manage_action", "knowledge_decision_open_source"):
            self.assertEqual(1, ids.count("@+id/" + name), name)
        bridge = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgePythonBridge.java").read_text()
        for method in ("decisionOverview", "decisionDetail"):
            self.assertIn("JSONObject " + method + "(", bridge)
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        self.assertIn("navigation.setVisibility(View.GONE)", hub)
        self.assertIn("private void closeDecisionDetail()", hub)
        for folder in ("values", "values-ru"):
            root = ET.parse(ROOT / f"res/{folder}/knowledge_strings.xml").getroot()
            names = [e.get("name") for e in root]
            self.assertEqual(len(names), len(set(names)), folder)
            for name in ("knowledge_decisions_pending", "knowledge_decisions_rejected",
                         "knowledge_decisions_history", "knowledge_decision_source_warning"):
                self.assertIn(name, names)

    def test_dpks_launcher_is_primary_only_for_its_flavor(self):
        manifest = ET.parse(ROOT / "AndroidManifest.xml").getroot()
        aliases = {a.get(ANDROID + "name"): a for a in manifest.iter("activity-alias")}
        self.assertTrue({".activity.MarkorLauncher", ".knowledge.KnowledgeLauncher"}
                        .issubset(aliases))
        for name, target, flag in (
            (".activity.MarkorLauncher", ".activity.MainActivity",
             "knowledge_markor_launcher_enabled"),
            (".knowledge.KnowledgeLauncher", ".knowledge.KnowledgeHubActivity",
             "knowledge_dpks_launcher_enabled"),
        ):
            alias = aliases[name]
            self.assertEqual(target, alias.get(ANDROID + "targetActivity"))
            self.assertEqual("@bool/" + flag, alias.get(ANDROID + "enabled"))
            self.assertEqual("true", alias.get(ANDROID + "exported"))
            self.assertTrue(any(x.get(ANDROID + "name") == "android.intent.action.MAIN"
                                for x in alias.iter("action")))
        for source, expected in (("main", {"knowledge_markor_launcher_enabled": "true",
                                           "knowledge_dpks_launcher_enabled": "false"}),
                                 ("flavorAtest", {"knowledge_markor_launcher_enabled": "false",
                                                  "knowledge_dpks_launcher_enabled": "true"})):
            folder = ROOT.parent / source / "res/values/knowledge_launcher.xml"
            values = {v.get("name"): v.text for v in ET.parse(folder).getroot()}
            self.assertEqual(expected, values)

    def test_note_editor_has_separate_workspace_chrome(self):
        manifest = ET.parse(ROOT / "AndroidManifest.xml").getroot()
        activity = next(a for a in manifest.iter("activity")
                        if a.get(ANDROID + "name") == ".knowledge.KnowledgeDocumentActivity")
        self.assertEqual("false", activity.get(ANDROID + "exported"))
        self.assertEqual("@style/Theme.Dpks.Knowledge", activity.get(ANDROID + "theme"))
        shell = ET.parse(ROOT / "res/layout/knowledge__document_activity.xml").getroot()
        ids = {x.get(ANDROID + "id") for x in shell.iter()}
        self.assertIn("@+id/toolbar", ids)
        self.assertIn("@+id/document__placeholder_fragment", ids)
        editor = (ROOT / "java/net/gsantner/markor/activity/DocumentActivity.java").read_text()
        self.assertIn("this instanceof KnowledgeDocumentActivity", editor)
        self.assertIn("R.layout.knowledge__document_activity", editor)
        bridge = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        self.assertIn("KnowledgeDocumentActivity.open(this, file)", bridge)

    def test_editor_review_and_link_controls_are_explicit_and_guarded(self):
        shell = ET.parse(ROOT / "res/layout/knowledge__document_activity.xml").getroot()
        tools = ET.parse(ROOT / "res/menu/knowledge_editor_tools.xml").getroot()
        ids = [element.get(ANDROID + "id", "") for root in (shell, tools) for element in root.iter()]
        for name in ("knowledge_editor_modes", "knowledge_editor_edit_button",
                     "knowledge_editor_preview_button", "knowledge_editor_inspect",
                     "knowledge_editor_save", "knowledge_editor_review_selection",
                     "knowledge_editor_backlinks",
                     "knowledge_editor_status"):
            self.assertEqual(1, ids.count("@+id/" + name), name)
        editor = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDocumentActivity.java").read_text()
        for required in ("setViewModeVisibility(preview)", "saveDocument(false)",
                         "inspectSelection(this,",
                         "markdown.codePointCount(0, start)", "cutsSurrogate(markdown,",
                         "reviewSavedFragment(", "readSavedNote(file.getCanonicalFile())",
                         "saved.equals(editorSnapshot)", "relativePath(file)",
                         "verifiedPossibleBacklinksReadOnly(", "onStop()"):
            self.assertIn(required, editor)
        bridge = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgePythonBridge.java").read_text()
        self.assertIn("JSONObject inspectSelection(", bridge)
        index = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeLocalIndex.java").read_text()
        self.assertIn("SQLiteDatabase.OPEN_READONLY", index)
        self.assertIn("last_scan_incomplete", index)
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        self.assertIn("reviewFromEditor(", hub)
        self.assertIn("expectedSourceHash.equals(", hub)
        self.assertIn("previewFragment(path, fragmentId, sourceHash)", hub)
        for folder in ("values", "values-ru"):
            strings = ET.parse(ROOT / f"res/{folder}/knowledge_strings.xml").getroot()
            names = {element.get("name") for element in strings}
            for name in ("knowledge_editor_edit", "knowledge_editor_preview",
                         "knowledge_editor_save", "knowledge_editor_saved",
                         "knowledge_editor_review_selection", "knowledge_editor_backlinks",
                         "knowledge_editor_save_first", "knowledge_editor_selection_multiple",
                         "knowledge_editor_source_invalid"):
                self.assertIn(name, names)

    def test_manual_interpretation_does_not_masquerade_as_source_extraction(self):
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        for item in ("knowledge_manual_punctuation_help",
                     "promptManualInterpretation(", "previewManualInterpretation(",
                     "packet.optBoolean(\"manual_interpretation\")",
                     "KnowledgePythonBridge.decideManual", "knowledge_manual_source_label",
                     "knowledge_manual_statement_label"):
            self.assertIn(item, hub)
        bridge = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgePythonBridge.java").read_text()
        self.assertIn("preview_manual_fragment", bridge)
        self.assertIn("record_manual_decision", bridge)
        for folder in ("values", "values-ru"):
            strings = ET.parse(ROOT / f"res/{folder}/knowledge_strings.xml").getroot()
            names = [element.get("name") for element in strings]
            self.assertEqual(len(names), len(set(names)), folder)
            for name in ("knowledge_manual_punctuation_help", "knowledge_manual_rephrase",
                         "knowledge_manual_source_label", "knowledge_manual_statement_label",
                         "knowledge_manual_separate_warning", "knowledge_manual_preview_failed"):
                self.assertIn(name, names)

    def test_editor_context_panel_separates_journal_and_unapproved_relations(self):
        shell = ET.parse(ROOT / "res/layout/knowledge__document_activity.xml").getroot()
        ids = [element.get(ANDROID + "id", "") for element in shell.iter()]
        self.assertNotIn("@+id/knowledge_editor_context", ids)
        for name in ("knowledge_editor_context_expand", "knowledge_editor_context_panel",
                     "knowledge_editor_context_summary", "knowledge_editor_context_records",
                     "knowledge_editor_context_relations_list",
                     "knowledge_editor_context_warning"):
            self.assertEqual(1, ids.count("@+id/" + name), name)
        panel = next(x for x in shell.iter()
                     if x.get(ANDROID + "id") == "@+id/knowledge_editor_context_panel")
        self.assertEqual("visible", panel.get(ANDROID + "visibility"))
        body = next(x for x in shell.iter()
                    if x.get(ANDROID + "id") == "@+id/knowledge_editor_context_body")
        self.assertEqual("gone", body.get(ANDROID + "visibility"))
        editor = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDocumentActivity.java").read_text()
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        formatter = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeRelationPresentation.java").read_text()
        self.assertIn("KnowledgeRelationPresentation.relationComparison(", editor)
        self.assertIn("KnowledgeRelationPresentation.relationComparison(", hub)
        self.assertIn("qualifiers(context, relation)", formatter)
        self.assertIn("knowledge_editor_structural_context", formatter)
        self.assertIn("knowledge_editor_structural_interval", formatter)
        for item in ("toggleKnowledgeContext()", "readSavedNote(file.getCanonicalFile())",
                     "KnowledgePythonBridge.editorContext(", "relation_index_state",
                     "accepted_records", "candidate_relations", "source_span_state",
                     "knowledge_editor_context_unsaved", "knowledge_editor_context_disclaimer",
                     "jumpToSavedSource(", "openRelatedNote(", "relativePath(candidate)"):
            self.assertIn(item, editor)
        bridge = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgePythonBridge.java").read_text()
        self.assertIn('"editor_note_context"', bridge)
        for folder in ("values", "values-ru"):
            strings = ET.parse(ROOT / f"res/{folder}/knowledge_strings.xml").getroot()
            names = [element.get("name") for element in strings]
            self.assertEqual(len(names), len(set(names)), folder)
            for name in ("knowledge_editor_context", "knowledge_editor_context_accepted",
                         "knowledge_editor_context_relations", "knowledge_editor_context_unsaved",
                         "knowledge_editor_context_index_stale",
                         "knowledge_editor_context_record_stale",
                         "knowledge_editor_context_conflict"):
                self.assertIn(name, names)

    def test_editor_dock_separates_evidence_relations_and_journal_rows(self):
        shell = ET.parse(ROOT / "res/layout/knowledge__document_activity.xml").getroot()
        list_scroll = next(e for e in shell.iter()
                           if e.get(ANDROID + "id") == "@+id/knowledge_editor_context_list_scroll")
        sections = ("knowledge_editor_context_records",
                    "knowledge_editor_context_relations_list",
                    "knowledge_editor_context_evidence_list")
        ordered = [e.get(ANDROID + "id", "").removeprefix("@+id/")
                   for e in list_scroll.iter()]
        for name in sections:
            self.assertEqual(1, ordered.count(name))
        self.assertEqual(sorted(ordered.index(name) for name in sections),
                         [ordered.index(name) for name in sections])
        headings = {e.get(ANDROID + "text") for e in list_scroll.iter()
                    if e.get(ANDROID + "accessibilityHeading") == "true"}
        self.assertIn("@string/knowledge_evidence_title", headings)
        java = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDocumentActivity.java").read_text()
        render = java.split("private void renderKnowledgeContext(", 1)[1].split(
            "private void appendContextWarning(", 1)[0]
        self.assertIn("addContextRow(accepted,", render)
        self.assertIn("addContextRow(related,", render)
        self.assertIn("addContextRow(evidence,", render)
        self.assertIn("showContextEvidence(group, selectedVault, context.optString", render)
        self.assertIn("if (relationCount == 0)", render)
        self.assertIn("if (evidenceCount == 0)", render)
        for signature in ("private void refreshKnowledgeContext()", "protected void onStop()"):
            body = java.split(signature, 1)[1].split("\n    private ", 1)[0] if signature.startswith("private") else java.split(signature, 1)[1].split("\n    @Override", 1)[0]
            for name in sections:
                self.assertIn("findViewById(R.id." + name + ")).removeAllViews()", body)
        for locale in ("values", "values-ru"):
            names = {e.get("name") for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            self.assertIn("knowledge_editor_context_empty_evidence", names)

    def test_editor_persistent_dock_expands_and_navigates_inline_with_stale_guard(self):
        shell = ET.parse(ROOT / "res/layout/knowledge__document_activity.xml").getroot()
        ids = [x.get(ANDROID + "id", "") for x in shell.iter()]
        for name in ("knowledge_editor_context_panel", "knowledge_editor_context_body",
                     "knowledge_editor_context_refresh", "knowledge_editor_context_expand",
                     "knowledge_editor_context_back", "knowledge_editor_context_navigation",
                     "knowledge_editor_context_detail_scroll",
                     "knowledge_editor_context_detail_content",
                     "knowledge_editor_context_list_scroll"):
            self.assertEqual(1, ids.count("@+id/" + name), name)
        java = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDocumentActivity.java").read_text()
        for marker in ("initializeContextDock()", "refreshKnowledgeContext()",
                       "setDockExpanded(", "showDockPage(", "navigateDockBack()",
                       "resetDockNavigation()", "dockPageHistory.size() >= 8",
                       "dockGeneration.incrementAndGet()", "currentDock(generation)",
                       "stopWatchingDockEdits()", "knowledge_editor_dock_stale",
                       "view -> inspectRecordEvidence(", "view -> openEvidenceOrigin(origin)",
                       "showDockPage(getString(R.string.knowledge_editor_evidence_title), body)"):
            self.assertIn(marker, java)
        # Core journal and conflict navigation no longer spawn nested modals.
        for section in ("showSourceKnowledge", "showContextRecord", "renderRecordEvidence"):
            start = java.index("private void " + section + "(")
            end = java.find("\n    private ", start + 1)
            snippet = java[start:end if end != -1 else None]
            self.assertNotIn("new AlertDialog.Builder", snippet, section)
        for locale in ("values", "values-ru"):
            names = {e.get("name") for e in ET.parse(
                ROOT / f"res/{locale}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_editor_dock_initial", "knowledge_editor_dock_refresh",
                         "knowledge_editor_dock_expand", "knowledge_editor_dock_collapse",
                         "knowledge_editor_dock_back", "knowledge_editor_dock_stale"):
                self.assertIn(name, names)

    def test_editor_source_alignment_uses_provenance_offsets_not_ambiguous_text(self):
        editor = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDocumentActivity.java").read_text()
        for marker in ("source_span_state", "source_span", "source_line", "source_column",
                       "knowledge_editor_context_source_snapshot",
                       "knowledge_editor_context_formal_statement",
                       "savedSnapshot.equals(disk)", "path.equals(relativePath(file))",
                       "buffer.offsetByCodePoints(0, start)",
                       "buffer.offsetByCodePoints(0, end)",
                       "knowledge_editor_context_span_unavailable"):
            self.assertIn(marker, editor)
        self.assertNotIn("currentText.indexOf(excerpt)", editor)
        bridge = (ROOT / "python/ksys_android_bridge.py").read_text()
        for marker in ("_verified_source_span", "markdown[start:end] != source[\"text\"]",
                       '"source_span_state": "verified"', '"source_span": [start, end]'):
            self.assertIn(marker, bridge)
        for folder in ("values", "values-ru"):
            names = {e.get("name") for e in ET.parse(
                ROOT / f"res/{folder}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_editor_context_source_snapshot",
                         "knowledge_editor_context_formal_statement",
                         "knowledge_editor_context_exact_location",
                         "knowledge_editor_context_span_unavailable",
                         "knowledge_editor_context_truncated_excerpt",
                         "knowledge_editor_context_comparison_disclaimer"):
                self.assertIn(name, names)

    def test_editor_literal_diff_is_bounded_read_only_and_clearly_not_semantic(self):
        folder = ROOT / "java/net/gsantner/markor/knowledge"
        editor = (folder / "KnowledgeDocumentActivity.java").read_text()
        comparer = (folder / "KnowledgeTextDiff.java").read_text()
        self.assertIn("KnowledgeTextDiff.compare(sourceExcerpt, formalStatement)", editor)
        self.assertIn('"verified".equals(record.optString("source_span_state"))', editor)
        self.assertIn('!record.optBoolean("source_text_truncated")', editor)
        self.assertIn('!record.optBoolean("statement_truncated")', editor)
        self.assertIn("new SpannableStringBuilder(content)", editor)
        self.assertIn("value.setText(decorated, TextView.BufferType.SPANNABLE)", editor)
        self.assertIn("MAX_LENGTH = 1024", comparer)
        self.assertIn("MAX_TOKENS = 128", comparer)
        self.assertIn("final int[][] suffix", comparer)
        self.assertNotIn("KnowledgePythonBridge.", comparer)
        for folder_name in ("values", "values-ru"):
            xml = ET.parse(ROOT / f"res/{folder_name}/knowledge_strings.xml").getroot()
            strings = {e.get("name"): e.text for e in xml}
            for name in ("knowledge_editor_text_diff_legend",
                         "knowledge_editor_text_diff_identical",
                         "knowledge_editor_text_diff_unavailable"):
                self.assertIn(name, strings)
            self.assertTrue(strings["knowledge_editor_text_diff_legend"])

    def test_editor_structural_diff_discloses_uncertainty_and_separate_epistemic_roles(self):
        editor = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDocumentActivity.java").read_text()
        bridge = (ROOT / "python/ksys_android_bridge.py").read_text()
        for marker in ("renderStructuralComparison(body,", "knowledge_editor_structural_unavailable",
                       "comparison.optBoolean(\"proves_truth\")",
                       "knowledge_editor_structural_disclaimer"):
            self.assertIn(marker, editor)
        for marker in ("_structural_editor_comparison(", "Formalizer(mode=\"import\")",
                       '"status": "unavailable"', '"proves_truth": False',
                       '"structured_comparison": _structural_editor_comparison('):
            self.assertIn(marker, bridge)
        for folder_name in ("values", "values-ru"):
            names = {element.get("name") for element in ET.parse(
                ROOT / f"res/{folder_name}/knowledge_strings.xml").getroot()}
            for name in ("knowledge_editor_structural_title",
                         "knowledge_editor_structural_same",
                         "knowledge_editor_structural_change",
                         "knowledge_editor_structural_unavailable",
                         "knowledge_editor_structural_disclaimer"):
                self.assertIn(name, names)

    def test_editor_has_responsive_keyboard_safe_workspace_with_permanent_rail(self):
        root = ET.parse(ROOT / "res/layout/knowledge__document_activity.xml").getroot()
        workspace = next(x for x in root.iter() if x.get(ANDROID + "id") ==
                         "@+id/knowledge_editor_workspace")
        children = [x.get(ANDROID + "id") for x in workspace]
        self.assertEqual(["@+id/knowledge_editor_context_panel",
                          "@+id/document__placeholder_fragment"], children)
        editor = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDocumentActivity.java").read_text()
        policy = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeEditorLayoutPolicy.java").read_text()
        for marker in ("applyResponsiveEditorLayout()", "WindowInsetsCompat.Type.ime()",
                       "setDockExpanded(false)", "DOCK_EXPANDED_STATE",
                       "onSaveInstanceState(final Bundle state)",
                       "onConfigurationChanged(final Configuration config)"):
            self.assertIn(marker, editor)
        self.assertIn("smallestDp >= 600 && width >= 720 && height >= 400", policy)
        self.assertIn("Math.max(96, Math.min(200,", policy)

    def test_library_pagination_is_bounded_and_reaches_beyond_250_notes(self):
        shell = ET.parse(ROOT / "res/layout/knowledge__activity.xml").getroot()
        ids = [x.get(ANDROID + "id") for x in shell.iter()]
        for item in ("knowledge_library_pagination", "knowledge_library_previous",
                     "knowledge_library_next", "knowledge_library_page_number"):
            self.assertEqual(1, ids.count("@+id/" + item))
        index = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeLocalIndex.java").read_text()
        hub = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        device = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDeviceQaRunner.java").read_text()
        for marker in ("SearchPage searchPage(", "LIMIT ? OFFSET ?",
                       "path COLLATE NOCASE, path COLLATE BINARY",
                       "SELECT COUNT(*)", "nextOffset"):
            self.assertIn(marker, index)
        for marker in ("LIBRARY_PAGE_SIZE = 60", "loadLibraryPage(",
                       "libraryNextOffset", "knowledge_library_page_range",
                       "STATE_LIBRARY_OFFSET", "queryGeneration.incrementAndGet()"):
            self.assertIn(marker, hub)
        self.assertIn('testIndex.searchPage("", 0, 60)', device)
        self.assertIn('"amber", total + 120, 60)', device)

    def test_editor_inline_highlights_are_ephemeral_and_approved_only(self):
        shell = ET.parse(ROOT / "res/layout/knowledge__document_activity.xml").getroot()
        tools = ET.parse(ROOT / "res/menu/knowledge_editor_tools.xml").getroot()
        ids = [element.get(ANDROID + "id", "") for root in (shell, tools) for element in root.iter()]
        for name in ("knowledge_editor_highlights", "knowledge_editor_highlight_legend"):
            self.assertEqual(1, ids.count("@+id/" + name), name)
        legend = next(x for x in shell.iter()
                      if x.get(ANDROID + "id") == "@+id/knowledge_editor_highlight_legend")
        self.assertEqual("gone", legend.get(ANDROID + "visibility"))
        bridge = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgePythonBridge.java").read_text()
        self.assertIn('"editor_note_highlights"', bridge)
        editor = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDocumentActivity.java").read_text()
        for marker in ("toggleEditorHighlights()", "BackgroundColorSpan",
                       "snapshot.offsetByCodePoints(previousUtf16,",
                       "snapshot.offsetByCodePoints(startUtf16, end - start)",
                       "text.setSpan(span,", "buffer.removeSpan(span)",
                       "addTextChangedListener(highlightWatcher)",
                       "removeTextChangedListener(highlightWatcher)",
                       "if (preview) clearEditorHighlights()",
                       "onStop()", "only_approved_journal_sources"):
            if marker == "only_approved_journal_sources":
                self.assertIn(marker, (ROOT / "python/ksys_android_bridge.py").read_text())
            else:
                self.assertIn(marker, editor)
        for folder in ("values", "values-ru"):
            names = {element.get("name") for element in ET.parse(
                ROOT / f"res/{folder}/knowledge_strings.xml").getroot()}
            for label in ("knowledge_editor_highlights", "knowledge_editor_highlights_hide",
                          "knowledge_editor_highlights_summary", "knowledge_editor_highlights_mixed",
                          "knowledge_editor_highlights_stale", "knowledge_editor_highlights_truncated"):
                self.assertIn(label, names)

    def test_editor_source_inspector_uses_cursor_and_verified_journal_history(self):
        shell = ET.parse(ROOT / "res/layout/knowledge__document_activity.xml").getroot()
        tools = ET.parse(ROOT / "res/menu/knowledge_editor_tools.xml").getroot()
        self.assertEqual(1, sum(x.get(ANDROID + "id") ==
                                "@+id/knowledge_editor_source_inspector"
                                for root in (shell, tools) for x in root.iter()))
        java = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDocumentActivity.java").read_text()
        for marker in ("inspectSourceKnowledge()", "editorSourceRecords(this,",
                       "snapshot.codePointCount(0, Math.min(a, b))",
                       "cutsSurrogate(snapshot, a)", "cutsSurrogate(snapshot, b)",
                       "path.equals(relativePath(file))", "saved.equals(snapshot)",
                       "showContextRecord(record, path,", "knowledge_editor_source_inspector_history",
                       'record.optJSONArray("history")'):
            self.assertIn(marker, java)
        bridge = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgePythonBridge.java").read_text()
        self.assertIn('"editor_source_records"', bridge)
        python = (ROOT / "python/ksys_android_bridge.py").read_text()
        self.assertIn('"only_verified_journal_sources": True', python)
        self.assertIn('"historical_total": len(matched) - active_total', python)
        for folder in ("values", "values-ru"):
            names = {e.get("name") for e in ET.parse(
                ROOT / f"res/{folder}/knowledge_strings.xml").getroot()}
            for label in ("knowledge_editor_source_inspector",
                          "knowledge_editor_source_inspector_none",
                          "knowledge_editor_source_inspector_summary",
                          "knowledge_editor_source_inspector_historical",
                          "knowledge_editor_source_inspector_history_partial"):
                self.assertIn(label, names)

    def test_editor_evidence_links_stay_in_editor_and_recheck_cross_note_source(self):
        java = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDocumentActivity.java").read_text()
        for marker in ("inspectRecordEvidence(", "renderRecordEvidence(",
                       "openEvidenceOrigin(", "selectIncomingSource(",
                       "verifiedEvidenceSpan(", "relative.equals(relativePath(target))",
                       "docSha.equals(sha256(disk))", "sourceSha.equals(sha256(disk.substring(a, b)))",
                       "saved.equals(current.getTextString())", "openAtSource(this, target,",
                       "JUMP_PATH", "JUMP_TEXT_SHA", "knowledge_editor_evidence_open"):
            self.assertIn(marker, java)
        bridge = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgePythonBridge.java").read_text()
        self.assertIn('"editor_record_evidence"', bridge)
        python = (ROOT / "python/ksys_android_bridge.py").read_text()
        self.assertIn('"only_journal_records": True, "read_only": True', python)
        self.assertIn('"navigation_verified": False', python)
        for folder in ("values", "values-ru"):
            names = {e.get("name") for e in ET.parse(
                ROOT / f"res/{folder}/knowledge_strings.xml").getroot()}
            for label in ("knowledge_editor_evidence_open", "knowledge_editor_evidence_origins",
                          "knowledge_editor_evidence_unverified", "knowledge_editor_evidence_conflict",
                          "knowledge_editor_evidence_unavailable", "knowledge_editor_evidence_truncated"):
                self.assertIn(label, names)

    def test_decision_review_previews_are_comparison_panels(self):
        core = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeHubActivity.java").read_text()
        for method in ("confirmRevision", "confirmSplit", "confirmMerge", "showRetractionPreview"):
            start = core.find("private void " + method)
            self.assertGreaterEqual(start, 0, method)
            end = core.find("\n    private ", start + 1)
            segment = core[start:end if end >= 0 else None]
            self.assertIn("KnowledgeDecisionReviewDialog.show(", segment, method)
        dialog = (ROOT / "java/net/gsantner/markor/knowledge/KnowledgeDecisionReviewDialog.java").read_text()
        for text in ("ScrollView", "MaterialCardView", "changedRanges", "setTextIsSelectable",
                     "setNegativeButton", "setPositiveButton"):
            self.assertIn(text, dialog)
        for locale in ("values", "values-ru"):
            elements = ET.parse(ROOT / f"res/{locale}/knowledge_strings.xml").getroot()
            names = {element.get("name") for element in elements}
            for label in ("knowledge_diff_before", "knowledge_diff_after", "knowledge_diff_proposed",
                          "knowledge_editor_source_notice", "knowledge_editor_back"):
                self.assertIn(label, names)


if __name__ == "__main__":
    unittest.main()
