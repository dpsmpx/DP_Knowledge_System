"""Regression for the offline, deterministic 20k Android LSH/RRF SQL mirror."""

import json
import math
from pathlib import Path
import sqlite3
import struct
import unittest
from contextlib import closing

from scripts.benchmark_stage19_hybrid import (
    DIMENSIONS, LSH_BITS, LSH_SAMPLES, LSH_TABLES,
    MAX_SEMANTIC_CANDIDATES, NEGATIVE_CASE, RRF_K, SYNONYM_CASE,
    aggregate_quality, basis, benchmark, build_synthetic_embeddings, lsh_buckets, lsh_probes,
    rrf_combine, search_semantic_mirror, synthetic_angular_noise_probe,
    synthetic_multichunk_cap_probe,
)
from scripts.benchmark_stage19_retrieval import build_synthetic_index


ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'third_party/markor/app/src/main/java/net/gsantner/markor/knowledge'


class Stage19HybridBenchmarkTests(unittest.TestCase):
    def test_python_lsh_constants_and_golden_vector_match_production_java(self):
        lsh = (JAVA / 'KnowledgeEmbeddingLsh.java').read_text()
        index = (JAVA / 'KnowledgeLocalIndex.java').read_text()
        ranking = (JAVA / 'KnowledgeHybridRanking.java').read_text()
        self.assertEqual((DIMENSIONS, LSH_TABLES, LSH_BITS, LSH_SAMPLES),
                         (8, 4, 10, 24))
        for text in ('TABLES = 4', 'BITS = 10', 'SAMPLES_PER_PLANE = 24',
                     '0x9e3779b9', '0x85ebca6b', '0xc2b2ae35',
                     '0x7feb352d', '0x846ca68b'):
            self.assertIn(text, lsh)
        self.assertIn(f'MAX_SEMANTIC_CANDIDATES = {MAX_SEMANTIC_CANDIDATES:_}', index)
        self.assertIn(f'RRF_K = {RRF_K}', ranking)
        self.assertEqual((1023, 1723, 3022, 3807), lsh_buckets(basis(0)))
        probes = lsh_probes(basis(0))
        self.assertEqual(44, len(probes))
        for table, signature in enumerate(lsh_buckets(basis(0))):
            self.assertEqual(signature, probes[table * 11])
            for bit in range(10):
                self.assertEqual(signature ^ (1 << bit), probes[table * 11 + bit + 1])
        with self.assertRaises(ValueError):
            lsh_buckets((1.0,))

    def test_rrf_fixture_unique_ranks_deterministic_ties_and_bounds(self):
        lexical = ['a.md', 'shared.md', 'a.md', 'b.md']
        semantic = ['c.md', 'shared.md']
        baseline = rrf_combine(['a.md', 'shared.md', 'b.md'], semantic)
        self.assertEqual(baseline, rrf_combine(lexical, semantic))
        self.assertEqual(baseline, rrf_combine(['', 'a.md', 'shared.md', 'b.md'], semantic))
        self.assertEqual(['shared.md', 'a.md', 'c.md', 'b.md'], baseline)
        for left, right, limit in (([], [], 25), (['a.md'] * 41, [], 24),
                                   ([], [], 0)):
            with self.assertRaises(ValueError):
                rrf_combine(left, right, limit)

    def test_lsh_sql_respects_scan_generation_complete_model_and_oversize(self):
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            labels = build_synthetic_index(connection, 512)
            extra = build_synthetic_embeddings(connection, 512, labels)
            expected = extra['synonym'].pop()
            self.assertEqual(3, len(search_semantic_mirror(connection, basis(5))))
            self.assertIn(expected, search_semantic_mirror(connection, basis(5)))
            self.assertEqual(search_semantic_mirror(connection, basis(5)),
                             search_semantic_mirror(connection, basis(5), policy='legacy'))
            connection.execute("UPDATE notes SET generation='stale' WHERE path=?",
                               (expected,))
            self.assertNotIn(expected, search_semantic_mirror(connection, basis(5)))
            connection.execute('UPDATE notes SET generation=? WHERE path=?',
                               ('synthetic-stage19', expected))
            connection.execute('UPDATE notes SET oversized=1 WHERE path=?', (expected,))
            self.assertNotIn(expected, search_semantic_mirror(connection, basis(5)))
            connection.execute('UPDATE notes SET oversized=0 WHERE path=?', (expected,))
            connection.execute('UPDATE embedding_notes SET completed=0 WHERE path=?',
                               (expected,))
            self.assertNotIn(expected, search_semantic_mirror(connection, basis(5)))
            connection.execute('UPDATE embedding_notes SET completed=1 WHERE path=?',
                               (expected,))
            connection.execute('UPDATE embedding_notes SET model_key=? WHERE path=?',
                               ('wrong-synthetic-model', expected))
            self.assertNotIn(expected, search_semantic_mirror(connection, basis(5)))
            for limit in (0, 41):
                with self.assertRaises(ValueError):
                    search_semantic_mirror(connection, basis(0), limit)
            for candidate_cap in (0, 60_001):
                with self.assertRaises(ValueError):
                    search_semantic_mirror(connection, basis(0), 8, candidate_cap)
            with self.assertRaises(ValueError):
                search_semantic_mirror(connection, basis(0), policy='unsupported')

    def test_multichunk_sql_deduplicates_by_path_and_excludes_partial_checkpoints(self):
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            labels = build_synthetic_index(connection, 512)
            build_synthetic_embeddings(connection, 512, labels)
            target = sorted(labels[0])[0]
            near = (0.9, math.sqrt(1 - 0.9 ** 2), 0., 0., 0., 0., 0., 0.)
            connection.execute('UPDATE embedding_chunks SET vector=? WHERE path=? AND chunk=0',
                               (struct.pack('<8f', *near), target))
            connection.execute('DELETE FROM embedding_lsh WHERE path=? AND chunk=0',
                               (target,))
            connection.executemany('INSERT INTO embedding_lsh VALUES (?,?,0)',
                                   ((bucket, target) for bucket in lsh_buckets(near)))
            connection.execute('INSERT INTO embedding_chunks VALUES (?,?,?)',
                               (target, 1, struct.pack('<8f', *basis(0))))
            connection.executemany('INSERT INTO embedding_lsh VALUES (?,?,1)',
                                   ((bucket, target) for bucket in lsh_buckets(basis(0))))
            connection.execute('UPDATE embedding_notes SET chunks=2,completed=1 WHERE path=?',
                               (target,))
            self.assertNotIn(target, search_semantic_mirror(connection, basis(0)))
            connection.execute('UPDATE embedding_notes SET completed=2 WHERE path=?',
                               (target,))
            ranked = search_semantic_mirror(connection, basis(0))
            self.assertEqual(1, ranked.count(target))
            self.assertEqual(6, len(ranked))

    def test_chunk_candidate_cap_can_hide_late_highest_cosine_note(self):
        probe = synthetic_multichunk_cap_probe()
        self.assertEqual(360, probe['synthetic_sources'])
        self.assertEqual(128, probe['chunks_per_source'])
        self.assertEqual(46_080, probe['total_chunks'])
        self.assertEqual(MAX_SEMANTIC_CANDIDATES, probe['production_candidate_cap'])
        self.assertTrue(probe['adaptive_policy_triggered'])
        self.assertFalse(probe['exact_target_retrieved_at_6_legacy_cap'])
        self.assertTrue(probe['exact_target_retrieved_at_6_exact_first_cap'])
        self.assertTrue(probe['exact_target_retrieved_at_6_without_cap'])
        self.assertNotIn('.md', str(probe))

    def test_overloaded_exact_and_neighbor_passes_do_not_spend_budget_twice(self):
        """A chunk in one exact and one neighbor bucket must be counted once."""
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            connection.executescript('''
                CREATE TABLE notes(path TEXT PRIMARY KEY, generation TEXT, oversized INTEGER);
                CREATE TABLE embedding_notes(path TEXT PRIMARY KEY, model_key TEXT,
                                             dimension INTEGER, chunks INTEGER, completed INTEGER);
                CREATE TABLE embedding_chunks(path TEXT, chunk INTEGER, vector BLOB,
                                              PRIMARY KEY(path,chunk));
                CREATE TABLE embedding_lsh(bucket INTEGER, path TEXT, chunk INTEGER,
                                           PRIMARY KEY(bucket,path,chunk));
            ''')
            from scripts.benchmark_stage19_hybrid import MODEL_KEY
            from scripts.benchmark_stage19_retrieval import GENERATION
            for path, cosine in (('a-overlap.md', .99), ('z-neighbor.md', .98),
                                 ('zz-unreachable.md', .80)):
                vec = [cosine, 0., 0., 0., 0., 0., 0., 0.]
                vec[7 if path == 'z-neighbor.md' else 1] = math.sqrt(1 - cosine * cosine)
                connection.execute('INSERT INTO notes VALUES (?,?,0)', (path, GENERATION))
                connection.execute('INSERT INTO embedding_notes VALUES (?,?,?,?,?)',
                                   (path, MODEL_KEY, 8, 1, 1))
                connection.execute('INSERT INTO embedding_chunks VALUES (?,?,?)',
                                   (path, 0, struct.pack('<8f', *vec)))
                connection.executemany('INSERT INTO embedding_lsh VALUES (?,?,0)',
                                       ((bucket, path) for bucket in lsh_buckets(vec)))
            self.assertEqual(['a-overlap.md', 'z-neighbor.md'],
                             search_semantic_mirror(connection, basis(0), 8,
                                                    candidate_cap=2, policy='exact_first'))
            self.assertEqual(['a-overlap.md', 'z-neighbor.md'],
                             search_semantic_mirror(connection, basis(0), 8,
                                                    candidate_cap=2))

    def test_noisy_vector_can_leave_all_lsh_probes_while_cosine_still_positive(self):
        angles = synthetic_angular_noise_probe()
        self.assertEqual([1.0, 0.99, 0.95, 0.9, 0.8],
                         [item['assigned_cosine'] for item in angles])
        self.assertEqual([4, 2, 1, 2, 0],
                         [item['tables_reaching_query_probes'] for item in angles])
        self.assertTrue(all(item['candidate_reachable'] for item in angles[:-1]))
        self.assertFalse(angles[-1]['candidate_reachable'])

    def test_labeled_diverse_queries_expose_gain_and_false_positive_cost(self):
        data = benchmark(512, 2)
        self.assertEqual(512, data['embeddings'])
        self.assert_partial_coverage(data, 512)
        self.assertEqual(7, len(data['queries']))
        self.assertEqual(synthetic_multichunk_cap_probe(), data['multichunk_cap_probe'])
        self.assertEqual(synthetic_angular_noise_probe(), data['angular_noise_probe'])
        self.assertEqual(data['mode'],
                         'synthetic_android_adaptive_lsh_rrf_sql_mirror_not_model_or_device')
        self.assertEqual(data['candidate_policy'],
                         'adaptive_exact_first_if_total_chunks_exceed_45000')
        for record in data['queries'][:5]:
            self.assertEqual(4, record['known_relevant'])
            for channel in ('lexical', 'legacy_semantic',
                            'synthetic_semantic', 'rrf_hybrid'):
                self.assertEqual(1, record[channel]['recall_at_6'])
                self.assertEqual(2, record[channel]['false_positive_at_6'])
        by_case = {item['case']: item for item in data['queries']}
        synonym = by_case[SYNONYM_CASE]
        self.assertEqual(0, synonym['lexical']['recall_at_6'])
        self.assertEqual(1, synonym['synthetic_semantic']['recall_at_6'])
        self.assertEqual(1, synonym['rrf_hybrid']['recall_at_6'])
        self.assertEqual(2, synonym['rrf_hybrid']['false_positive_at_6'])
        negative = by_case[NEGATIVE_CASE]
        self.assertEqual(0, negative['known_relevant'])
        self.assertIsNone(negative['rrf_hybrid']['recall_at_6'])
        self.assertEqual(2, negative['rrf_hybrid']['false_positive_at_6'])
        self.assertEqual(0, negative['lexical']['retrieved_at_6'])
        self.assertNotIn('.md', json.dumps(data))  # no synthetic note paths in output
        self.assertIn('not a model evaluation', ' '.join(data['limitations']))
        for stage in ('lexical_lookup', 'legacy_semantic_lookup',
                      'semantic_lookup', 'rrf_fusion', 'hybrid_lookup_total'):
            self.assertGreaterEqual(data[stage]['p95_ms'], data[stage]['p50_ms'])

    def test_aggregate_quality_does_not_count_no_gold_as_perfect_recall(self):
        channels = ('lexical', 'legacy_semantic', 'synthetic_semantic', 'rrf_hybrid')
        positive = {'recall_at_6': .5, 'precision_at_6': .5,
                    'false_positive_at_6': 3}
        negative = {'recall_at_6': None, 'precision_at_6': 0.,
                    'false_positive_at_6': 2}
        report = aggregate_quality([
            {'known_relevant': 4, **dict.fromkeys(channels, positive)},
            {'known_relevant': 0, **dict.fromkeys(channels, negative)},
        ])
        for channel in channels:
            self.assertEqual(.5, report[channel]['macro_recall_at_6'])
            self.assertEqual(.25, report[channel]['macro_precision_at_6'])
            self.assertEqual(2, report[channel]['no_gold_false_positives_at_6'])
            self.assertIsNone(aggregate_quality([])[channel]['macro_recall_at_6'])

    def assert_partial_coverage(self, data, notes):
        self.assertEqual(1., data['embedding_coverage'])
        partial = data['partial_embedding_coverage']
        self.assertEqual(notes // 2, partial['completed_embeddings'])
        self.assertEqual(.5, partial['embedding_coverage'])
        self.assertEqual('NOT_RUN', data['real_local_model']['status'])
        self.assertEqual('NOT_RUN', data['android_device']['status'])
        for full, row in zip(data['queries'], partial['queries']):
            self.assertEqual(full['case'], row['case'])
            self.assertEqual(full['known_relevant'], row['known_relevant'])
            self.assertEqual(full['lexical'], row['lexical'])
            if row['known_relevant']:
                self.assertLessEqual(row['synthetic_semantic']['true_positive_at_6'],
                                     row['gold_with_completed_embedding'])
        self.assertEqual(0, partial['queries'][5]['gold_with_completed_embedding'])
        self.assertEqual(0, partial['queries'][5]['rrf_hybrid']['recall_at_6'])
        self.assertEqual(6, data['aggregate_quality']['rrf_hybrid']['positive_queries'])
        self.assertEqual(1, data['aggregate_quality']['rrf_hybrid']['no_gold_queries'])
        for percentile in ('p50_ms', 'p95_ms'):
            self.assertGreaterEqual(data['hybrid_lookup_total'][percentile],
                                    data['lexical_lookup'][percentile])

    def test_large_corpus_preserves_labels_without_real_vectors_or_external_io(self):
        data = benchmark(20_000, 2)
        self.assertEqual(20_000, data['synthetic_notes'])
        self.assertEqual(20_000, data['embeddings'])
        self.assert_partial_coverage(data, 20_000)
        self.assertEqual(1, data['queries'][0]['rrf_hybrid']['recall_at_6'])
        self.assertEqual(0, data['queries'][5]['lexical']['recall_at_6'])
        self.assertEqual(1, data['queries'][5]['rrf_hybrid']['recall_at_6'])
        self.assertIsNone(data['queries'][6]['rrf_hybrid']['recall_at_6'])

    def test_rejects_unbounded_workload_before_allocating(self):
        for count, repeats in ((0, 1), (511, 1), (20_001, 1), (512, 0), (512, 31)):
            with self.assertRaises(ValueError):
                benchmark(count, repeats)


if __name__ == '__main__':
    unittest.main()
