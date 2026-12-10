import io.github.pasichdev.sealite.*;
import androidx.sqlite.*;
import java.nio.file.*;
import java.util.*;

/** Disposable Linux/JVM evidence only; never opens an application database. JDK 17+. */
class SealiteHostProbe {
 static void require(boolean value) { if (!value) throw new AssertionError("Qualification assertion failed"); }
 static void exec(SQLiteConnection c, String sql) { try(SQLiteStatement s=c.prepare(sql)) { while(s.step()) {} } }
 static String text(SQLiteConnection c,String sql) { try(SQLiteStatement s=c.prepare(sql)) { require(s.step());return s.getText(0); } }
 static long number(SQLiteConnection c,String sql) { try(SQLiteStatement s=c.prepare(sql)) { require(s.step());return s.getLong(0); } }
 static SealiteKey key(int seed) { byte[] b=new byte[32];for(int i=0;i<32;i++)b[i]=(byte)(seed+i);try{return SealiteKey.Companion.raw(b);}finally{Arrays.fill(b,(byte)0);} }
 // Send source over stdin: embedded SQL quotes never enter a Windows command-line argument.
 static void runPython(String python, String source, Path database, String phase) throws Exception {
  Process process=new ProcessBuilder(python,"-X","utf8","-",database.toString())
    .redirectOutput(ProcessBuilder.Redirect.INHERIT)
    .redirectError(ProcessBuilder.Redirect.INHERIT).start();
  try(var input=process.getOutputStream()) {
   input.write(source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }
  int exit=process.waitFor();
  if(exit!=0) throw new AssertionError("Python qualification phase failed: "+phase+" (exit "+exit+")");
 }
 public static void main(String[] args) throws Exception {
  Path root=Files.createTempDirectory("vineshield-sealite-qualification-");
  Path file=root.resolve("encrypted.db");
  try(SealiteKey k=key(31);SealiteKey wrong=key(93)) {
   try(SealiteDriver d=new SealiteDriver(k);SQLiteConnection c=d.open(file.toString())) {
    require(!text(c,"PRAGMA cipher_version").isBlank());require(number(c,"PRAGMA cipher_status")==1);
    System.out.println("CIPHER="+text(c,"PRAGMA cipher_version"));
    System.out.println("SQLITE="+text(c,"SELECT sqlite_version()"));
    System.out.println("CRYPTO="+text(c,"PRAGMA cipher_provider"));
    System.out.println("CRYPTO_VERSION="+text(c,"PRAGMA cipher_provider_version"));
    exec(c,"CREATE TABLE sample(id INTEGER PRIMARY KEY AUTOINCREMENT, value TEXT, payload BLOB)");
    try(SQLiteStatement s=c.prepare("INSERT INTO sample(value,payload) VALUES(?1,?2)")) {
     s.bindText(1,"Лоза 🍇\u0000tail");s.bindBlob(2,new byte[]{0,1,-1,42});require(!s.step());s.reset();s.clearBindings();
     s.bindNull(1);s.bindBlob(2,new byte[0]);require(!s.step());
    }
    try(SQLiteStatement s=c.prepare("SELECT value,payload FROM sample ORDER BY id")) {
     require(s.step());require(s.getText(0).equals("Лоза 🍇\u0000tail"));require(Arrays.equals(s.getBlob(1),new byte[]{0,1,-1,42}));
     require(s.step());require(s.isNull(0));require(s.getBlob(1).length==0);require(!s.step());
    }
    exec(c,"BEGIN IMMEDIATE");exec(c,"INSERT INTO sample(value) VALUES('rolled back')");exec(c,"ROLLBACK");require(number(c,"SELECT count(*) FROM sample")==2);
    require(text(c,"PRAGMA integrity_check").equals("ok"));
    try(SQLiteStatement s=c.prepare("PRAGMA cipher_integrity_check")){require(!s.step());}
    System.out.println("PASS statements_unicode_nul_blob_null_reset_rollback_integrity");
    require(text(c,"PRAGMA journal_mode=WAL").equalsIgnoreCase("wal"));exec(c,"PRAGMA wal_autocheckpoint=0");
    exec(c,"INSERT INTO sample(value) VALUES('committed WAL marker for qualification')");
    Path wal=Path.of(file+"-wal");require(Files.size(wal)>0);
    require(!new String(Files.readAllBytes(wal),java.nio.charset.StandardCharsets.ISO_8859_1).contains("committed WAL marker for qualification"));
    try(SQLiteConnection reader=d.open(file.toString())) {require(number(reader,"SELECT count(*) FROM sample")==3);}
    System.out.println("PASS wal_second_connection");
   }
   byte[] before=Files.readAllBytes(file);
   try(SealiteDriver d=new SealiteDriver(wrong)) {
    boolean failed=false;
    try(SQLiteConnection ignored=d.open(file.toString())) {} catch(Throwable e) {require(Sealite.errorOf(e)==SealiteError.WRONG_KEY);failed=true;}
    require(failed);
   }
   require(Arrays.equals(before,Files.readAllBytes(file)));
   require(Sealite.check(file.toString(),k)==Sealite.CheckResult.Ok.INSTANCE);
   require(Sealite.check(root.resolve("missing.db").toString(),k)==Sealite.CheckResult.Missing.INSTANCE);
   require(!Files.exists(root.resolve("missing.db")));
   try(SealiteDriver d=new SealiteDriver(k);SQLiteConnection c=d.open(file.toString())) {require(number(c,"SELECT count(*) FROM sample")==3);}
   System.out.println("PASS wrong_key_preserves_source_correct_reopen_missing_probe_no_create");
   Sealite.rekey(file.toString(),k,wrong);
   require(Sealite.check(file.toString(),k)==Sealite.CheckResult.WrongKey.INSTANCE);
   try(SealiteDriver d=new SealiteDriver(wrong);SQLiteConnection c=d.open(file.toString())) {require(number(c,"SELECT count(*) FROM sample")==3);}
   System.out.println("PASS rekey_success_path");
   // Python creates a closed, synthetic ordinary SQLite source. This helper never accepts an external DB path.
   Path plain=root.resolve("plain.db"), copy=root.resolve("copy.db");
   String py="import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); c.executescript(\"CREATE TABLE sample(id INTEGER PRIMARY KEY AUTOINCREMENT,value TEXT); INSERT INTO sample(value) VALUES('synthetic'); DELETE FROM sample; INSERT INTO sample(value) VALUES('retained'); CREATE INDEX sample_value ON sample(value); CREATE TRIGGER forbid_delete BEFORE DELETE ON sample BEGIN SELECT RAISE(ABORT,'protected'); END; PRAGMA user_version=15; PRAGMA application_id=123;\"); c.close()";
   String python=args.length==1?args[0]:"python3";
   runPython(python,py,plain,"create plaintext fixture");
   byte[] original=Files.readAllBytes(plain);
   try(SealiteDriver d=new SealiteDriver(k)) {
    boolean refused=false;try(SQLiteConnection ignored=d.open(plain.toString())){}catch(Throwable e){require(Sealite.errorOf(e)==SealiteError.NOT_ENCRYPTED);refused=true;}require(refused);
   }
   Sealite.encryptPlaintext(plain.toString(),copy.toString(),k);
   require(Arrays.equals(original,Files.readAllBytes(plain)));
   try(SealiteDriver d=new SealiteDriver(k);SQLiteConnection c=d.open(copy.toString())) {
    require(number(c,"PRAGMA user_version")==15);require(number(c,"PRAGMA application_id")==123);
    require(number(c,"SELECT seq FROM sqlite_sequence WHERE name='sample'")==2);
    require(text(c,"SELECT value FROM sample").equals("retained"));
    require(number(c,"SELECT count(*) FROM sqlite_schema WHERE name IN ('sample_value','forbid_delete')")==2);
   }
   byte[] destination=Files.readAllBytes(copy);boolean refused=false;
   try {Sealite.encryptPlaintext(plain.toString(),copy.toString(),k);}catch(IllegalArgumentException e){refused=true;}
   require(refused);require(Arrays.equals(destination,Files.readAllBytes(copy)));require(Arrays.equals(original,Files.readAllBytes(plain)));
   System.out.println("PASS plaintext_refusal_export_metadata_sequences_nonoverwrite");
   String read="import sqlite3,sys; c=sqlite3.connect(sys.argv[1]);\ntry: c.execute('SELECT * FROM sqlite_schema').fetchall()\nexcept sqlite3.DatabaseError: sys.exit(0)\nsys.exit(1)";
   runPython(python,read,copy,"ordinary SQLite rejection");
   System.out.println("PASS ordinary_sqlite_cannot_read");
   System.out.println("RESULT=HOST_PROBE_PASSED_NOT_ANDROID_OR_IOS_QUALIFICATION");
  } finally {
   try(var paths=Files.walk(root)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}
  }
 }
}
