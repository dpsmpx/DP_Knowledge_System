"""Contract regression for the entirely synthetic Stage 19 lexical baseline."""

from pathlib import Path
import re
import sqlite3
import unittest
from contextlib import closing

from scripts.benchmark_stage19_retrieval import (
    MAX_EVIDENCE_QUESTION_CHARS,
    QUESTION_FILLERS,
    benchmark,
    fts_evidence_phrase,
    fts_evidence_query,
    fts_evidence_terms,
    search_path_order_or_baseline,
    search_production_lexical_mirror,
    search_two_pass_baseline,
    synthetic_diverse_query_probe,
    title_evidence_term_matches,
)


class Stage19RetrievalBenchmarkTests(unittest.TestCase):
    def test_python_mirror_tracks_production_question_fillers(self):
        java = (Path(__file__).resolve().parents[1] / 'third_party/markor/app/src/main/'
                'java/net/gsantner/markor/knowledge/KnowledgeMarkdownMetadata.java').read_text()
        method = java.split('private static boolean isQuestionFiller(', 1)[1]
        method = method.split('private static void addTarget(', 1)[0]
        self.assertEqual(QUESTION_FILLERS, frozenset(re.findall(r'case "([^"]+)":', method)))
        self.assertIn('MAX_EVIDENCE_QUESTION_CHARS = 1200', java)
        self.assertEqual(1200, MAX_EVIDENCE_QUESTION_CHARS)

    def test_only_bounded_queries_and_no_raw_fts_syntax(self):
        self.assertEqual('"amber*" OR "violet*"',
                         fts_evidence_query('amber, violet; amber'))
        self.assertEqual('', fts_evidence_query('a/b; 23'))
        self.assertEqual(8, len(fts_evidence_query(
            'alpha bravo charlie delta echo foxtrot golf hotel india').split(' OR ')))
        self.assertEqual('"amber* violet*"', fts_evidence_phrase('Which amber violet?'))
        self.assertEqual('"синтез* память*"', fts_evidence_phrase('Какие синтез память?'))
        self.assertEqual('"which*"', fts_evidence_query('Which?'))
        self.assertEqual('', fts_evidence_phrase('alpha bravo charlie delta echo'))
        self.assertEqual('"amber* violet*"',
                         fts_evidence_phrase('Tell me about amber violet'))
        self.assertEqual('"память* синтез*"',
                         fts_evidence_phrase('Расскажи, что известно про память синтез?'))
        self.assertEqual('"tell*" OR "about*"', fts_evidence_query('tell about'))
        boundary = 'amber' + ' ' * (MAX_EVIDENCE_QUESTION_CHARS - 5)
        self.assertEqual('"amber*"', fts_evidence_query(boundary))
        self.assertEqual('', fts_evidence_query(boundary + 'x'))
        self.assertEqual('', fts_evidence_phrase(boundary + 'x'))

    def test_measures_current_sql_shortlist_and_known_ground_truth(self):
        result = benchmark(notes=2048, repeats=2)
        self.assertEqual(2048, result['synthetic_notes'])
        self.assertIn('not_android_or_hybrid', result['mode'])
        self.assertEqual(5, len(result['queries']))
        self.assertEqual(5, len(result['natural_question_cases']))
        self.assertEqual({
            'notes': 10, 'candidate_scan_cap_per_pass': 8,
            'previous_two_pass_missed_titled_source': True,
            'title_promoted_to_rank_3': True,
            'opposing_phrase_sources_still_first': True,
        }, result['title_promotion_probe'])
        self.assertEqual(synthetic_diverse_query_probe(), result['diverse_query_probe'])
        self.assertTrue(all(q['known_relevant'] == 4 for q in result['queries']))
        for row in result['queries']:
            self.assertEqual(24, row['retrieved_24'])
            self.assertEqual(0, row['baseline_or_path_recall_at_24'])
            self.assertEqual(0, row['baseline_two_pass_recall_at_24'])
            self.assertEqual(1, row['recall_at_6'])
            self.assertGreaterEqual(row['recall_at_24'], row['recall_at_6'])
            self.assertLessEqual(row['recall_at_24'], 1)
            self.assertNotIn('group-', str(row))  # no synthetic source path in report
        for row in result['natural_question_cases']:
            self.assertTrue(row['same_shortlist_as_bare_terms'])
            self.assertEqual(1, row['recall_at_6'])
            self.assertEqual(round(4 / 6, 4), row['precision_at_6'])
            self.assertEqual(1, row['recall_at_24'])

    def test_diverse_synthetic_labels_expose_expected_lexical_gaps(self):
        probe = synthetic_diverse_query_probe()
        self.assertEqual(14, probe['synthetic_notes'])
        self.assertEqual(probe, synthetic_diverse_query_probe())  # deterministic SQL
        cases = {row['case']: row for row in probe['cases']}
        self.assertEqual({
            'english_phrase', 'natural_question', 'russian_inflection',
            'title_metadata', 'five_term_query', 'overlapping_prefixes',
            'synonym_without_expansion', 'no_relevant_document',
        }, set(cases))
        for name in ('english_phrase', 'natural_question', 'russian_inflection',
                     'title_metadata', 'five_term_query', 'overlapping_prefixes'):
            self.assertEqual(1, cases[name]['recall_at_6'], name)
        self.assertEqual(2, cases['english_phrase']['true_positive_at_6'])
        self.assertEqual(4, cases['english_phrase']['false_positive_at_6'])
        self.assertEqual(5, cases['overlapping_prefixes']['false_positive_at_6'])
        self.assertEqual(0, cases['synonym_without_expansion']['recall_at_6'])
        self.assertEqual(0, cases['synonym_without_expansion']['retrieved_at_6'])
        self.assertIsNone(cases['no_relevant_document']['recall_at_6'])
        self.assertEqual(0, cases['no_relevant_document']['retrieved_at_6'])
        for row in cases.values():
            self.assertEqual(row['retrieved_at_6'], row['true_positive_at_6']
                             + row['false_positive_at_6'])
            self.assertNotIn('.md', str(row))  # no synthetic source paths exposed

    def test_rejects_unbounded_workloads_before_allocating(self):
        for count, repeats in ((0, 1), (511, 1), (20_001, 1), (512, 0), (512, 31)):
            with self.assertRaises(ValueError):
                benchmark(count, repeats)

    def test_uses_sqlite_fts4_not_substring_matching(self):
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            connection.execute('CREATE TABLE notes (id INTEGER, path TEXT, title TEXT,'
                               ' generation TEXT, oversized INTEGER)')
            connection.execute('CREATE VIRTUAL TABLE documents_fts'
                               ' USING fts4(path,title,body,tokenize=unicode61)')
            connection.execute('INSERT INTO notes VALUES (1,?,?,?,0)',
                               ('safe.md', 'test', 'synthetic-stage19'))
            connection.execute('INSERT INTO documents_fts(docid,path,title,body)'
                               ' VALUES (1,?,?,?)', ('safe.md', 'test', 'Amber violet'))
            self.assertEqual(['safe.md'], search_production_lexical_mirror(
                connection, 'amber violet', 24))
            self.assertEqual([], search_production_lexical_mirror(
                connection, 'cobalt willow', 24))

    def test_current_generation_and_oversized_notes_never_occupy_evidence_slots(self):
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            connection.execute('CREATE TABLE notes (id INTEGER, path TEXT, title TEXT,'
                               ' generation TEXT, oversized INTEGER)')
            connection.execute('CREATE VIRTUAL TABLE documents_fts'
                               ' USING fts4(path,title,body,tokenize=unicode61)')
            for ident, path, generation, oversized in (
                    (1, 'a-stale.md', 'old-generation', 0),
                    (2, 'b-oversized.md', 'synthetic-stage19', 1),
                    (3, 'z-valid.md', 'synthetic-stage19', 0)):
                connection.execute('INSERT INTO notes VALUES (?,?,?,?,?)',
                                   (ident, path, 'test', generation, oversized))
                connection.execute('INSERT INTO documents_fts(docid,path,title,body)'
                                   ' VALUES (?,?,?,?)',
                                   (ident, path, 'test', 'amber violet'))
            self.assertEqual(['z-valid.md'], search_production_lexical_mirror(
                connection, 'amber violet', 24))
            self.assertEqual(['z-valid.md'], search_path_order_or_baseline(
                connection, 'amber violet', 24))

    def test_equal_casefold_paths_keep_a_stable_binary_tiebreaker(self):
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            connection.execute('CREATE TABLE notes (id INTEGER, path TEXT, title TEXT,'
                               ' generation TEXT, oversized INTEGER)')
            connection.execute('CREATE VIRTUAL TABLE documents_fts'
                               ' USING fts4(path,title,body,tokenize=unicode61)')
            for ident, path in ((1, 'a.md'), (2, 'B.md'), (3, 'A.md')):
                connection.execute('INSERT INTO notes VALUES (?,?,?,?,0)',
                                   (ident, path, 'test', 'synthetic-stage19'))
                connection.execute('INSERT INTO documents_fts(docid,path,title,body)'
                                   ' VALUES (?,?,?,?)',
                                   (ident, path, 'test', 'amber violet'))
            for _ in range(3):
                self.assertEqual(['A.md', 'a.md', 'B.md'],
                                 search_production_lexical_mirror(
                                     connection, 'amber violet', 24))

    def test_partial_or_fallback_retains_matches_without_inventing_evidence(self):
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            connection.execute('CREATE TABLE notes (id INTEGER, path TEXT, title TEXT,'
                               ' generation TEXT, oversized INTEGER)')
            connection.execute('CREATE VIRTUAL TABLE documents_fts'
                               ' USING fts4(path,title,body,tokenize=unicode61)')
            connection.execute('INSERT INTO notes VALUES (1,?,?,?,0)',
                               ('partial.md', 'test', 'synthetic-stage19'))
            connection.execute('INSERT INTO documents_fts(docid,path,title,body)'
                               ' VALUES (1,?,?,?)', ('partial.md', 'test', 'Only amber'))
            self.assertEqual(['partial.md'], search_production_lexical_mirror(
                connection, 'amber violet', 6))
            self.assertEqual(['partial.md'], search_path_order_or_baseline(
                connection, 'amber violet', 6))

    def test_conjunction_is_ranked_before_alphabetically_earlier_partial_hit(self):
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            connection.execute('CREATE TABLE notes (id INTEGER, path TEXT, title TEXT,'
                               ' generation TEXT, oversized INTEGER)')
            connection.execute('CREATE VIRTUAL TABLE documents_fts'
                               ' USING fts4(path,title,body,tokenize=unicode61)')
            for ident, path, body in ((1, 'a.md', 'Only amber'),
                                      (2, 'z.md', 'Both amber violet')):
                connection.execute('INSERT INTO notes VALUES (?,?,?,?,0)',
                                   (ident, path, 'test', 'synthetic-stage19'))
                connection.execute('INSERT INTO documents_fts(docid,path,title,body)'
                                   ' VALUES (?,?,?,?)', (ident, path, 'test', body))
            self.assertEqual(['a.md', 'z.md'], search_path_order_or_baseline(
                connection, 'amber violet', 2))
            self.assertEqual(['z.md', 'a.md'], search_production_lexical_mirror(
                connection, 'amber violet', 2))

    def test_adjacent_phrase_beats_earlier_separated_terms_without_hiding_conflicts(self):
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            connection.execute('CREATE TABLE notes (id INTEGER, path TEXT, title TEXT,'
                               ' generation TEXT, oversized INTEGER)')
            connection.execute('CREATE VIRTUAL TABLE documents_fts'
                               ' USING fts4(path,title,body,tokenize=unicode61)')
            for ident, path, body in (
                    (1, 'a.md', 'amber synthetic-distance violet'),
                    (2, 'y.md', 'amber violet supports claim'),
                    (3, 'z.md', 'amber violet refutes claim')):
                connection.execute('INSERT INTO notes VALUES (?,?,?,?,0)',
                                   (ident, path, 'test', 'synthetic-stage19'))
                connection.execute('INSERT INTO documents_fts(docid,path,title,body)'
                                   ' VALUES (?,?,?,?)', (ident, path, 'test', body))
            self.assertEqual(['a.md', 'y.md'], search_two_pass_baseline(
                connection, 'amber violet', 2))
            self.assertEqual(['y.md', 'z.md'], search_production_lexical_mirror(
                connection, 'Which amber violet?', 2))
            # Retrieval retains opposite synthetic evidence; it cannot decide truth.
            self.assertEqual([], search_production_lexical_mirror(
                connection, 'cobalt willow', 2))

    def test_no_unjustified_synonym_expansion(self):
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            connection.execute('CREATE TABLE notes (id INTEGER, path TEXT, title TEXT,'
                               ' generation TEXT, oversized INTEGER)')
            connection.execute('CREATE VIRTUAL TABLE documents_fts'
                               ' USING fts4(path,title,body,tokenize=unicode61)')
            connection.execute('INSERT INTO notes VALUES (1,?,?,?,0)',
                               ('couch.md', 'Furniture', 'synthetic-stage19'))
            connection.execute('INSERT INTO documents_fts(docid,path,title,body)'
                               ' VALUES (1,?,?,?)', ('couch.md', 'Furniture', 'couch'))
            self.assertEqual(['couch.md'], search_production_lexical_mirror(
                connection, 'couch', 2))
            self.assertEqual([], search_production_lexical_mirror(
                connection, 'sofa', 2))

    def test_bounded_title_relevance_uses_complete_words_and_distinct_prefixes(self):
        terms = fts_evidence_terms('Tell me about amber violet')
        self.assertEqual(['amber', 'violet'], terms)
        self.assertEqual(2, title_evidence_term_matches(
            'Violets related to amberlight', terms))
        self.assertEqual(0, title_evidence_term_matches(
            'chamber and ultraviolet', terms))
        self.assertEqual(1, title_evidence_term_matches('amber amber amber', terms))
        self.assertEqual(2, title_evidence_term_matches(
            'ПАМЯТЬ и СИНТЕЗ', fts_evidence_terms('Расскажи про память синтез')))
        self.assertEqual(0, title_evidence_term_matches('x' * 255 + 'ambermore', terms))
        self.assertEqual(1, title_evidence_term_matches(' ' * 250 + 'amber!', terms))
        self.assertEqual(1, title_evidence_term_matches(
            'amberlight', ['amber', 'amberl']))

    def test_late_title_promoted_within_pass_without_overriding_phrase_priority(self):
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            connection.execute('CREATE TABLE notes (id INTEGER, path TEXT, title TEXT,'
                               ' generation TEXT, oversized INTEGER)')
            connection.execute('CREATE VIRTUAL TABLE documents_fts'
                               ' USING fts4(path,title,body,tokenize=unicode61)')
            for ident, path, title, body in (
                    (1, 'a.md', 'Generic', 'amber synthetic-distance violet'),
                    (2, 'b.md', 'Generic', 'amber synthetic-distance violet'),
                    (3, 'y.md', 'Generic', 'amber violet supports a claim'),
                    (4, 'z.md', 'Violet related to Amber',
                     'amber synthetic-distance violet'),
                    (5, 'z-partial.md', 'Violet', 'Only violet')):
                connection.execute('INSERT INTO notes VALUES (?,?,?,?,0)',
                                   (ident, path, title, 'synthetic-stage19'))
                connection.execute('INSERT INTO documents_fts(docid,path,title,body)'
                                   ' VALUES (?,?,?,?)', (ident, path, title, body))
            self.assertEqual(['y.md', 'z.md', 'a.md', 'b.md', 'z-partial.md'],
                             search_production_lexical_mirror(
                                 connection, 'Which amber violet?', 5))
            # The first two paths are all the bounded window can see: do not
            # promise a global ranking or silently scan the whole vault.
            self.assertEqual(['y.md', 'z.md'], search_production_lexical_mirror(
                connection, 'amber violet', 2))

    def test_title_promotion_never_exceeds_two_times_the_requested_scan_window(self):
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            connection.execute('CREATE TABLE notes (id INTEGER, path TEXT, title TEXT,'
                               ' generation TEXT, oversized INTEGER)')
            connection.execute('CREATE VIRTUAL TABLE documents_fts'
                               ' USING fts4(path,title,body,tokenize=unicode61)')
            for ident in range(1, 7):
                path = f'{ident:02d}.md'
                title = 'Amber violet' if ident == 6 else 'Generic'
                connection.execute('INSERT INTO notes VALUES (?,?,?,?,0)',
                                   (ident, path, title, 'synthetic-stage19'))
                connection.execute('INSERT INTO documents_fts(docid,path,title,body)'
                                   ' VALUES (?,?,?,?)', (ident, path, title, 'amber violet'))
            # limit=2 => 4 scanned phrase candidates; item 06 is intentionally
            # beyond that window although its title is a perfect match.
            self.assertEqual(['01.md', '02.md'], search_production_lexical_mirror(
                connection, 'amber violet', 2))

    def test_device_qa_late_english_and_russian_titles_survive_path_decoys(self):
        # Exact artificial adversary from the Android LEX-PHRASE-19 failure:
        # each title is beyond a six-result (12-candidate) body-only window.
        with closing(sqlite3.connect(':memory:')) as connection, connection:
            connection.execute('CREATE TABLE notes (id INTEGER, path TEXT, title TEXT,'
                               ' generation TEXT, oversized INTEGER)')
            connection.execute('CREATE VIRTUAL TABLE documents_fts'
                               ' USING fts4(path,title,body,tokenize=unicode61)')
            rows = []
            for ident in range(30):
                rows.extend([
                    (f'a-{ident:02d}.md', 'Decoy',
                     'Amber synthetic-distance violet.'),
                    (f'r-{ident:02d}.md', 'Ложное совпадение',
                     'Память synthetic-distance синтез.'),
                ])
            rows.extend([
                ('z-refute.md', 'Evidence', 'Amber violet refutes an artificial claim.'),
                ('z-support.md', 'Evidence', 'Amber violet supports an artificial claim.'),
                ('z-r-refute.md', 'Доказательство',
                 'Память синтез опровергает вымышленное утверждение.'),
                ('z-r-support.md', 'Доказательство',
                 'Память синтез поддерживает вымышленное утверждение.'),
                ('z-title-en.md', 'Violet related to amber',
                 'Amber synthetic-distance violet.'),
                ('z-title-ru.md', 'Синтез и память',
                 'Память synthetic-distance синтез.'),
            ])
            for ident, (path, title, body) in enumerate(rows, 1):
                connection.execute('INSERT INTO notes VALUES (?,?,?,?,0)',
                                   (ident, path, title, 'synthetic-stage19'))
                connection.execute('INSERT INTO documents_fts(docid,path,title,body)'
                                   ' VALUES (?,?,?,?)', (ident, path, title, body))
            self.assertEqual(['z-refute.md', 'z-support.md', 'z-title-en.md'],
                             search_production_lexical_mirror(
                                 connection, 'Tell me about amber violet', 6)[:3])
            self.assertEqual(['z-r-refute.md', 'z-r-support.md', 'z-title-ru.md'],
                             search_production_lexical_mirror(
                                 connection, 'Расскажи, что известно про память синтез?', 6)[:3])


if __name__ == '__main__':
    unittest.main()
