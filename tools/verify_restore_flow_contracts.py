"""Bounded P05 source checks; not Kotlin, Compose, ActivityResult or UIKit execution.

Self-contained: no imports from older delivery verification scripts.
"""
from pathlib import Path
import hashlib,re,unittest
ROOT=Path(__file__).resolve().parents[1]
BASE=ROOT/'shared/src'
CORE=BASE/'commonMain/kotlin/com/rncoding/testvineshield/core'
def text(path):return path.read_text(encoding='utf-8')
VM=text(CORE/'presentation/backup/RestoreViewModel.kt')
SCREEN=text(CORE/'presentation/backup/RestoreScreen.kt')
READER=text(CORE/'presentation/backup/BackupDocumentReader.kt')
ANDROID=text(BASE/'androidMain/kotlin/com/rncoding/testvineshield/core/presentation/backup/BackupDocumentReader.android.kt')
IOS=text(BASE/'iosMain/kotlin/com/rncoding/testvineshield/core/presentation/backup/BackupDocumentReader.ios.kt')
class Contracts(unittest.TestCase):
 def test_engine_and_archive_contracts_are_unchanged(self):
  # Reviewed baselines plus P06G immutable Json-format reuse; all validation flags/branches retained.
  # The second removes redundant serialization imports plus one blank-line change.
  # Do not replace this with an arbitrary locally computed checksum or blanket filtering.
  expected_hashes={'data/backup/BackupRestoreEngineImpl.kt': '361f49c33500a46789fb41f78cebc9232dcc9cd7fe4bae8898edcc93946e33b4', 'data/backup/BackupImportValidation.kt': '35c98f4f83a211596f817131c1181fb1a5950e55456252803bf1ebaf0d561cb9', 'data/backup/BackupImportFields.kt': '2b7d92b2251b57093d3cfc07e7f3007da9c28d611fc6c236974c4c3773927365', 'data/backup/BackupPayloadCodec.kt': '93ac204bff903509d13da4c1586345d471ee838bcf1e5bc402065c2f422b34f3', 'data/backup/BackupTablePolicy.kt': '32760a9babc3477838145998a505326cd87593d370b8d6a463c5149c18c1fdaa', 'data/backup/LegacyBackupTablePolicyV1.kt': 'aeb826e132fa7d2a757bbabd0a971d714459de41aea409324e5f6723f1dac81c', 'data/backup/LegacyBackupTablePolicyV2.kt': 'e533b1c87b8ba1862350a793d326586efc852c3ab4022c732901e3452c00a7c8', 'domain/backup/BackupRestoreEngine.kt': '267fe0803ef6745ec4e7db9a2ac4fc3d482f02482768b2290c1bf82f5b0de6eb', 'data/local/database/VineshieldDatabase.kt': '4d126de84fc669df95c95ea18d9b7d01d2c820d753bfd76aa363c65127e9bc88'}
  # P10B2B exact reviewed changes; see CONTRACT_BASELINE_REVIEW.md in the delivery.
  reviewed_p10b2b={'data/backup/BackupRestoreEngineImpl.kt': '1aba493c7a99b71c83f28dc1b39eee5e680a732ea0421482c78101f31d840ec9', 'data/backup/BackupImportValidation.kt': 'a3dca6ad4c2635c908349d48c7b68750257126e36a4a50ae8c1aebbd92f3197c', 'data/backup/BackupImportFields.kt': '2b04802512dabe2cb8d1d74c796dbf94843d6b1bb4bf304541b91b07e089b9fa', 'data/backup/BackupPayloadCodec.kt': 'fc62a499d8c6b2ac7362c1bf40a33d6f61c574740ab397966ab1627e2d05ed12', 'data/backup/BackupTablePolicy.kt': 'fdf49ba459cc9ab2236b77c4fa13aad03932a93602911cf77115ffebe6d84caf', 'data/local/database/VineshieldDatabase.kt': '581efc7e246d46f9272393191e0e4752b1395aa3d91ac40129e1c49aae94c8b2'}
  # P10B3B2H reviewed: two consent entities/schema17 and live consent exclusions only.
  reviewed_p10b3b2h={'data/backup/BackupImportValidation.kt': '0cdf5723d1be2bb73ed16bb59512af843218d8c964cdc930dcd8d1e570397064', 'data/backup/BackupTablePolicy.kt': '03595a3f23f3c1729d84fe5926b9983ce6fd83c7647a0f45867d2b2976626297', 'data/local/database/VineshieldDatabase.kt': 'a7ee9de7d0ada761c3a2d9a1232a47b418a2366531a7610cb09e4ea8502155a5'}
  # M reviewed schema18 entity/exclusion and frozen payload5 kind gate.
  reviewed_p10b3b2m={'data/backup/BackupTablePolicy.kt': '4d57975afef4c16b3aeeeff983b2b5fe5898645fb2824edfde6c6aee25ff8d84', 'data/local/database/VineshieldDatabase.kt': '4cbd12c69944c9af2ad88dce8e377bce35a8e1f23c26bc4adb2accdfb4ff2747', 'data/backup/BackupImportValidation.kt': '5ee63cbaaceee77a17ed263125f0ac4a568eb1f530457029bd746eea3d6f5c51'}
  # R reviewed payload6 kind gate, live failure exclusion and additive schema19 entity.
  reviewed_p10b3b2r={'data/backup/BackupImportValidation.kt': 'e0a8fa6c2316342f2af29c37886dd9b9bd98f96d2bbcf24c7e9c9a1594cc694f', 'data/backup/BackupTablePolicy.kt': '021f9285e62c3f30caf628b33e904d8a68b1f5a3d54cad63e92c4bdae0609046', 'data/local/database/VineshieldDatabase.kt': '00991aab558f8ac52cd970d69b73a87d2ff90b9f1c73cb723d63c60c7a4801c4'}
  # Z reviewed: Room20 version and capture source-version constant only; table graph unchanged.
  reviewed_p10b3b2z={'data/backup/BackupTablePolicy.kt': '2b6deb05ab6ea10fd64ec37915df143f2bc2945749c32d8e46437ffc243e827b', 'data/local/database/VineshieldDatabase.kt': 'f7344bdf42786d1e208ffcea4bbde902b29093f406d3640c9c55ba70cbb2abec'}
  for relative,digest in expected_hashes.items():
   accepted={digest}
   if relative in reviewed_p10b3b2z: accepted.add(reviewed_p10b3b2z[relative])
   if relative in reviewed_p10b3b2r: accepted.add(reviewed_p10b3b2r[relative])
   if relative in reviewed_p10b3b2m: accepted.add(reviewed_p10b3b2m[relative])
   if relative in reviewed_p10b3b2h: accepted.add(reviewed_p10b3b2h[relative])
   if relative in reviewed_p10b2b: accepted.add(reviewed_p10b2b[relative])
   if relative=='data/backup/BackupImportValidation.kt':
    accepted.add('ffd3c28f234e18174bf6a45f315aed9bd224b469acfdeed97bef24500992dab1')
    accepted.add('4becc23e5dbc28c43b5b0f82bfcf2f785dcd03d5dfec1f425c7ffe8f6a6bbb0b') # P06G reviewed Json reuse only
    accepted.add('628a06a3e7f67c3f1e62172a7a99247b155967ddb22793e3374a1b20bbfb5dcd') # P06G1 reviewed: two unused imports removed, blank line only
    accepted.add('989974f857c9ea7f39b1281354f5ec8a385dd4fd3da0f59a21f8c03492e704f6') # P10B2B1: reviewed upload; two redundant serialization imports removed and one blank line added
   actual=hashlib.sha256(text(CORE/relative).encode('utf-8')).hexdigest()
   self.assertIn(actual,accepted,f'{relative}: source differs from reviewed baselines; inspect the diff before changing the verifier.')
 def test_navigation_persists_only_a_registered_route(self):
  route=text(CORE/'presentation/navigation/AppRoute.kt')
  self.assertRegex(route,r'@Serializable\s+data object RestoreRoute : AppRoute')
  self.assertIn('subclass(RestoreRoute::class)',text(CORE/'presentation/navigation/VineshieldNavgationState.kt'))
  self.assertIn('entry<RestoreRoute>',text(CORE/'presentation/navigation/AuthenticatedApp.kt'))
  self.assertIn('onRestore = { navigationState.navigate(RestoreRoute) }',text(CORE/'presentation/navigation/AuthenticatedApp.kt'))
 def test_restore_does_not_save_private_drafts(self):
  for source in (VM,SCREEN):
   executable='\n'.join(line for line in source.splitlines() if not line.lstrip().startswith(('/**','*','//')))
   self.assertNotRegex(executable,r'\b(rememberSaveable|SavedStateHandle|Serializable)\b')
  self.assertIn('generation++',VM);self.assertIn('current!==boundSession',VM)
 def test_android_picker_orphan_guard_and_read_only_access(self):
  self.assertIn('ActivityResultContracts.OpenDocument()',ANDROID)
  self.assertIn('pickerInFlight',ANDROID);self.assertIn('request?.complete(uri)',ANDROID)
  self.assertIn('openInputStream(uri)',ANDROID);self.assertIn('input.read(it)',ANDROID)
  self.assertNotRegex(ANDROID,r'openOutputStream|deleteDocument|takePersistableUriPermission|readBytes\(')
  self.assertEqual(1,ANDROID.count('rememberSaveable {'))
 def test_ios_copied_coordinated_stream_and_scope_cleanup(self):
  for token in ('forOpeningContentTypes=listOf(UTTypeData),asCopy=true','coordinateReadingItemAtURL','startAccessingSecurityScopedResource','stopAccessingSecurityScopedResource','input.close()','continuation.isActive','retainedDelegate=null'):
   self.assertIn(token,IOS)
  self.assertNotRegex(IOS,r'writeToFile|removeItemAt|dataWithContents|NSData\.create')
 def test_common_reader_bounds_match_current_envelope(self):
  self.assertIn('MAX_BACKUP_DOCUMENT_BYTES = 64 * 1024 * 1024 + 113',READER)
  self.assertIn('if(count>maxBytes-total)',READER);self.assertIn('if(total<113',READER)
  self.assertIn('VSHLDBK1',READER);self.assertIn('checkCancellation()',READER)
 def test_permission_and_owned_buffer_cleanup_exist_at_all_boundaries(self):
  for source in (ANDROID,IOS):
   self.assertIn('if(!mayRead())',source);self.assertIn('task.cancelAndJoin()',source)
   self.assertIn('if(!delivered) ownedBytes?.fill(0)',source)
  self.assertIn('chunks.forEach { it.fill(0) }',READER)
  self.assertIn('envelope?.fill(0)',VM);self.assertIn("secret.fill('\\u0000')",VM)
 def test_explicit_confirmation_and_uncertain_commit_outcome(self):
  self.assertEqual(1,VM.count('engine.commit('))
  self.assertNotIn('engine.commit(',SCREEN)
  self.assertIn('if(!validateConfirmation()) return',VM)
  self.assertIn('commitInvoked=true',VM);self.assertIn('RestoreNotice.OutcomeUnknown',VM)
  self.assertIn('sessions.getSessionState()',VM)
  self.assertIn('restore_confirm_help',SCREEN);self.assertIn('vm.confirmRestore()',SCREEN)
 def test_old_unavailable_restore_copy_is_removed(self):
  self.assertNotIn('backup_restore_pending',text(CORE/'presentation/backup/BackupScreen.kt'))
  for lang in ('values','values-bg'):
   resource=text(BASE/'commonMain/composeResources'/lang/'strings.xml')
   self.assertNotIn('backup_restore_pending',resource)
   self.assertIn('name="restore_account_help"',resource)
   self.assertIn('name="restore_conflict_help"',resource)
 def test_picker_and_reading_controls_have_distinct_ownership(self):
  self.assertIn('interface ProgressBackupDocumentReader : BackupDocumentReader',READER)
  self.assertIn('reader is ProgressBackupDocumentReader',VM)
  self.assertIn('phase=RestorePhase.Reading',VM)
  self.assertIn('stillCurrent(token,session) && !_state.value.cancelling',VM)
  self.assertIn('if(state.phase!=RestorePhase.Selecting)',SCREEN)
  self.assertIn('restore_picker_cancel_help',SCREEN);self.assertIn('restore_clear_file',SCREEN)
  self.assertIn('restore_reading',SCREEN)
  for source in (ANDROID,IOS):
   self.assertIn('object: ProgressBackupDocumentReader',source)
   self.assertEqual(1,source.count('onReading()'))
   self.assertLess(source.index('onReading()'),source.index('val bytes=withContext('))
  self.assertLess(ANDROID.index('selection.await()'),ANDROID.index('onReading()'))
  self.assertLess(IOS.index('} ?: return@async BackupReadResult.Cancelled'),IOS.index('onReading()'))
 def test_singleton_engine_and_restore_viewmodel_bound(self):
  di=text(CORE.parent/'di/CommonModule.kt')
  self.assertEqual(1,di.count('single<com.rncoding.testvineshield.core.domain.backup.BackupRestoreEngine>'))
  self.assertEqual(1,di.count('presentation.backup.RestoreViewModel(ownerId, get(), get(), get())'))
if __name__=='__main__':unittest.main(verbosity=2)
