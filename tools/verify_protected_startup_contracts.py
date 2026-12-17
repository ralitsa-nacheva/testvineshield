"""Bounded source guards, not Kotlin parsing, Gradle execution or native encryption proof."""
from pathlib import Path
import unittest
ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'shared/src'
def source(src,relative):return (SRC/src/'kotlin/com/rncoding/testvineshield'/relative).read_text(encoding='utf-8')
class Contracts(unittest.TestCase):
    def test_platform_graphs_bind_only_protected_provider(self):
        for src,prefix in [('androidMain','Android'),('iosMain','Ios')]:
            s=source(src,f'di/{prefix}Module.kt')
            self.assertIn(f'create{prefix}ProtectedDatabaseProvider(',s)
            self.assertNotIn('createVineshieldDatabaseProvider(',s)
            self.assertNotIn('single<DatabaseFactory>',s)
            self.assertIn('onClose { it?.requestClose() }',s)
            self.assertIn('get<VineshieldDatabaseProvider>().requireReady()',s)
    def test_catalogue_seeding_follows_provider_initialization(self):
        s=source('commonMain','di/CommonModule.kt')
        initialization=s.index('get<VineshieldDatabaseProvider>().initialize()')
        reconciliation=s.index('get<com.rncoding.testvineshield.core.domain.disease_risk.alerts.RiskAlertConsentRecipeReconciler>().reconcile()')
        seeding=s.index('get<DiseaseCatalogueSeeder>().seed()')
        self.assertLess(initialization,reconciliation)
        self.assertLess(reconciliation,seeding)
    def test_platform_factories_select_fixed_candidate_and_memory_schema(self):
        for src,prefix in [('androidMain','Android'),('iosMain','Ios')]:
            s=source(src,f'core/data/local/database/{prefix}ProtectedDatabaseProvider.kt')
            for token in ['DatabaseProtectionLayout.CANDIDATE','roomSourceSchemaProof','inMemoryDatabaseBuilder','scopedProtectedRoom']:
                self.assertIn(token,s)
    def test_worker_waits_before_lazy_database_consumers(self):
        s=source('androidMain','core/worker/WeatherHistoryRiskWorker.kt')
        self.assertLess(s.index('appInitializer.ensureInitialized()'),s.index('authorizeBackgroundWork()('))
    def test_live_provider_keeps_scope_until_cancellation(self):
        s=source('commonMain','core/data/local/database/VineshieldDatabaseProvider.kt')
        body=s[s.index('internal fun createProtectedVineshieldDatabaseProvider'):s.index('/**')]
        for token in ['RetainedDatabaseProvider','lifecycle.withDatabase','publish(handle.requireOpen().database)','awaitCancellation()']:
            self.assertIn(token,body)
if __name__=='__main__':unittest.main(verbosity=2)
