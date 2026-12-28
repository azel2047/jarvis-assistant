# Naskah Presentasi & Panduan Demo — Project Akhir PBO STT-NF

- **Judul Project**: J.A.R.V.I.S (*Just A Rather Very Intelligent System*) — Aplikasi Asisten Desktop AI Lintas Platform Berbasis Java 21 & PostgreSQL
- **Mata Kuliah**: Pemrograman Berorientasi Objek (PBO)
- **Dosen Pengampu**: Nasrul, M.Kom.
- **Durasi Target**: 12–15 Menit (5 Anggota + Live Demo)
- **Repositori**: `https://github.com/azel2047/jarvis-assistant`

---

## Ringkasan Urutan & Pembagian Waktu

| Urutan | Pembicara | Slide | Fokus Materi & File di IntelliJ | Durasi |
|---|---|---|---|---|
| 1 | **Ugroseno Dwi Prakastyo** | Slide 1–3 | Pembukaan, masalah, solusi, & arsitektur `JarvisApplication` + `JarvisCore` | 2 menit |
| 2 | **Ridho Addin** | Slide 4–5 | ERD 19 tabel, `KoneksiDB`, `JarvisDao` (Interface), `BaseDao` (Abstract Class), 7 DAO, `LEFT JOIN` & `PreparedStatement` | 3 menit |
| 3 | **Abdul Basith Hilmy** | Slide 6 | Polimorfisme `LLMProvider`, `AIProviderRegistry`, `NaturalIntentRouter`, & `ToolCallingEngine` | 2,5 menit |
| 4 | **Muhammad Yusuf Fathurrahman** | Slide 7–8 | 11 layar JavaFX (`BorderPane`, `Canvas`), Hybrid STT (`GeminiSttEngine` + `WhisperCppEngine`), TTS Gemini Live (`Fenrir`), & interupsi `Space`/`Esc` | 2,5 menit |
| 5 | **Mulki Fahrudien** | Slide 9–12 | `OSAdapter`, Zero-Trust `PermissionManager`, `SecretManager`, 111 test JUnit 5, & **Live Demo** + Penutup | 4–5 menit |

---

## Naskah Siap Baca Per Anggota

### 1. Ugroseno Dwi Prakastyo — Pembukaan, Masalah, & Arsitektur Inti (Slide 1–3 | ~2 Menit)

**Slide 1 (Cover):**
> "Assalamu'alaikum warahmatullahi wabarakatuh. Selamat pagi/siang Pak Nasrul dan teman-teman sekalian. Perkenalkan kami dari kelompok project J.A.R.V.I.S, beranggotakan 5 orang: saya sendiri **Ugroseno Dwi Prakastyo**, lalu **Ridho Addin**, **Abdul Basith Hilmy**, **Muhammad Yusuf Fathurrahman**, dan **Mulki Fahrudien**. Hari ini kami akan mempresentasikan project akhir Pemrograman Berorientasi Objek kami, yaitu **J.A.R.V.I.S — Just A Rather Very Intelligent System**, aplikasi asisten desktop AI lintas platform berbasis Java 21, JavaFX 21, dan PostgreSQL 16."

**Slide 2 (Masalah & Solusi):**
> "Latar belakang project ini sederhana: saat mahasiswa atau developer bekerja, kami terus berpindah-pindah antar aplikasi—buka browser, kirim pesan, ambil screenshot, cek sistem, dan bertanya ke AI di web. Masalahnya, AI berbasis web terpisah dari sistem operasi lokal, datanya tidak tersimpan di database lokal, dan tidak bisa dipakai saat offline.
> Karena itu kami membangun J.A.R.V.I.S: asisten desktop yang menggabungkan **AI hybrid lokal dan cloud**, **basis data PostgreSQL yang persisten**, **interaksi suara real-time**, serta **keamanan Zero-Trust** agar setiap aksi berisiko tinggi wajib mendapat persetujuan pengguna."

**Slide 3 (Arsitektur Sistem):**
> "Secara arsitektur, titik masuk aplikasi ada di `JarvisApplication` yang mewarisi `Application` dari JavaFX. Seluruh subsistem—mulai dari database, AI core, memori, kontrol OS, suara, sampai keamanan—dikoordinasikan lewat satu kelas inti `JarvisCore` menggunakan pola **Facade dan Composition**. Dengan pemisahan modul ini, setiap komponen bisa diuji secara terpisah dan mudah dikembangkan. Selanjutnya, bagian basis data dan penerapan konsep inti PBO akan dijelaskan oleh **Ridho Addin**."

---

### 2. Ridho Addin — ERD 19 Tabel, JDBC, Interface, & Abstract Class DAO (Slide 4–5 | ~3 Menit)

**Slide 4 (ERD 19 Tabel):**
> "Terima kasih. Untuk penyimpanan data persisten, kami merancang database PostgreSQL bernama `jarvis_assistant` dengan **19 entitas berelasi** dan 4 skrip migrasi (`V001` sampai `V004`).
> Relasi utamanya mencakup:
> - **1 ke Banyak (1:N)**: `users` ke `conversations` lalu ke `messages`, lengkap dengan `ON DELETE CASCADE` agar tidak ada data yatim.
> - **1 ke 0..1**: `memories` ke `memory_embeddings` untuk memisahkan teks memori dari vektor embedding.
> - **1 ke 1 (1:1)**: `users` ke `voice_settings` dan `device_settings`.
> Selain DB-first, `ConversationService` juga punya `ConversationJournal` sebagai fallback lokal jika PostgreSQL sedang offline."

**Slide 5 (Penerapan PBO: `KoneksiDB`, `JarvisDao`, `BaseDao`, & `LEFT JOIN`):**
*(Buka sekilas `KoneksiDB.java`, `BaseDao.java`, dan `ConversationDao.java` di IntelliJ jika dosen minta lihat kode)*
> "Di lapisan akses data ini kami menerapkan langsung konsep inti PBO:
> 1. **Koneksi JDBC & Enkapsulasi**: `KoneksiDB` di package `util` membungkus connection pool **HikariCP** (`DatabaseConnectionPool`).
> 2. **Interface & Abstract Class**: Kami mendefinisikan interface `JarvisDao` dengan kontrak `tableName()` dan `countRows()`, lalu diimplementasikan oleh abstract class `BaseDao`.
> 3. **Inheritance & Method Overriding**: Ketujuh kelas DAO—seperti `UserDao`, `ConversationDao`, `MemoryDao`, sampai `SecurityDao`—mewarisi `BaseDao` dan meng-override `tableName()`.
> 4. **Query JOIN & Keamanan SQL**: Seluruh query memakai **`PreparedStatement`** dengan parameter `?` untuk mencegah SQL Injection, termasuk fitur pencarian percakapan di `ConversationDao.searchConversations()` yang memakai **`LEFT JOIN`** antara tabel `conversations` dan `messages`.
> Selanjutnya untuk polimorfisme AI dan tool calling akan dijelaskan oleh **Abdul Basith Hilmy**."

---

### 3. Abdul Basith Hilmy — Polimorfisme AI Core, Intent Router, & Tool Calling (Slide 6 | ~2,5 Menit)

**Slide 6 (Polimorfisme `LLMProvider` & Alur Perintah):**
*(Tunjukkan `LLMProvider.java`, `AIProviderRegistry.java`, atau `NaturalIntentRouter.java` jika diminta)*
> "Terima kasih. Di bagian AI Core, konsep **Polymorphism** paling terlihat pada interface `LLMProvider`. Interface ini memiliki tiga implementasi berbeda:
> 1. `OllamaProvider` untuk model lokal yang berjalan offline,
> 2. `OllamaCloudProvider` untuk Ollama Cloud, dan
> 3. `CloudAIProvider` untuk endpoint OpenAI-Compatible.
>
> Di dalam `AIProviderRegistry.routeAndStream()`, kode cukup memanggil `primary.streamGenerate(...)` melalui variabel bertipe interface `LLMProvider`. Java secara dinamis memilih implementasi sesuai mode **LOCAL**, **CLOUD**, atau **HYBRID**, lengkap dengan fallback otomatis bila provider utama gagal.
>
> Sebelum memanggil LLM, input pengguna melewati `NaturalIntentRouter` terlebih dahulu. Perintah yang jelas—seperti buka aplikasi, kontrol musik Spotify, ambil screenshot atau rekam layar ke folder `~/Documents`, maupun kirim pesan WhatsApp—dieksekusi secara deterministik tanpa menunggu LLM. Sedangkan perintah majemuk atau pertanyaan bebas diteruskan ke LLM dengan `ToolCallingEngine` yang mendukung berbagai tool terdaftar seperti `open_application`, `open_url`, `send_whatsapp`, `capture_screen`, dan `record_screen`. Berikutnya, antarmuka dan sistem suara akan dijelaskan oleh **Muhammad Yusuf Fathurrahman**."

---

### 4. Muhammad Yusuf Fathurrahman — Antarmuka JavaFX (11 Layar) & Voice Intelligence (Slide 7–8 | ~2,5 Menit)

**Slide 7 (11 Layar JavaFX):**
> "Terima kasih. Pada sisi antarmuka, kami membangun **11 layar operasional** menggunakan JavaFX 21—masing-masing mewarisi `BorderPane`—mulai dari Main AI Core dengan orbital visualizer (`AICoreVisualizer` yang mewarisi `Canvas`), Conversation Center, Memory Center, System Control, Automation, Computer Vision, AI Config, Voice Lab, Security Center, hingga Settings."

**Slide 8 (Arsitektur Suara Hybrid & Interupsi Instan):**
> "Untuk interaksi suara, kami menerapkan polimorfisme yang sama pada dua interface:
> - **`SpeechToTextEngine`**: menggabungkan `GeminiSttEngine` (`gemini-3.5-flash-lite`) untuk ucapan dekat mikrofon agar akurat pada Bahasa Indonesia santai dan istilah teknis seperti HTML, API, dan SQL, dengan fallback otomatis ke `WhisperCppEngine` (`whisper.cpp` lokal) saat offline. Input mikrofon disaring dengan **VAD 50 ms + pre-roll 500 ms** agar konsonan awal tidak terpotong dan klik keyboard diabaikan.
> - **`TextToSpeechEngine`**: memakai `GeminiLiveTTSEngine` berbasis WebSocket Native Audio 24 kHz (suara *Fenrir*) melalui Python sidecar non-blocking, dilengkapi cache lokal respon `"Ya?"` di bawah 50 milidetik.
>
> Dari sisi kenyamanan pengguna, pertanyaan dan perintah langsung bisa diucapkan tanpa harus selalu menyebut *'Halo Jarvis'*, tetap menyaring obrolan latar, dan pengguna bisa memotong jawaban JARVIS kapan saja secara instan dengan menekan tombol **`Space`** (interupsi + langsung bicara) atau **`Esc`** (berhenti tenang). Selanjutnya keamanan, pengujian, dan live demo akan dibawakan oleh **Mulki Fahrudien**."

---

### 5. Mulki Fahrudien — Keamanan, Pengujian (111 Test), Live Demo, & Penutup (Slide 9–12 | ~4–5 Menit)

**Slide 9 (Keamanan Zero-Trust & Lintas Platform):**
> "Terima kasih. Untuk dukungan lintas sistem operasi, kami menggunakan interface `OSAdapter` dengan implementasi `MacOSAdapter`, `WindowsAdapter`, dan `LinuxAdapter`.
> Dari sisi keamanan, kami menerapkan prinsip **Zero-Trust**:
> - `SecretManager` menyimpan API key ke **OS Keychain** native (atau enkripsi **AES-256-GCM** sebagai fallback) dan otomatis menyensor kredensial di log.
> - `PermissionManager` membagi seluruh aksi menjadi risiko **LOW**, **MEDIUM**, dan **HIGH**. Aksi sensitif seperti hapus file, kontrol layar, atau kirim WhatsApp **wajib** memunculkan dialog persetujuan pengguna, dan seluruh kejadian dicatat ke tabel Audit Log."

**Slide 10 (Hasil Pengujian Otomatis):**
> "Untuk menjamin kualitas kode, kami menulis pengujian otomatis menggunakan **JUnit 5 dan Mockito** yang dijalankan lewat Maven Surefire. Hasil eksekusi terakhir mencatat **111 pengujian otomatis lulus penuh (0 gagal, 0 error)**, mencakup routing AI, persistensi DB + jurnal, privasi lokal, pembatalan task, enkripsi kredensial, STT/TTS Gemini Live, hingga uji UI JavaFX."

**Slide 11 (LIVE DEMO — ~3 Menit):**
> "Sekarang saya akan mendemonstrasikan aplikasi J.A.R.V.I.S secara langsung dari IntelliJ IDEA."

#### Urutan Live Demo (Jalankan Run Configuration `JARVIS` di IntelliJ):
1. **Navigasi 11 Layar (30 detik)**:
   - Tunjukkan badge status di header (`DB: POSTGRES ONLINE`, `AI`, `MIC`).
   - Buka drawer kiri, tunjukkan sekilas **Conversation Center** (fitur search `LEFT JOIN`), **Memory Center**, dan **Voice Lab**.
2. **Perintah Desktop & File ke `~/Documents` (45 detik)**:
   - Ketik atau ucapkan: `"Screenshot layar"` (atau `"Buka Chrome"`).
   - Tunjukkan respon sukses dan file `jarvis_screenshot_....png` tersimpan langsung di folder `~/Documents`.
3. **Tanya AI + Suara `Fenrir` + Interupsi `Space` (45 detik)**:
   - Ucapkan/ketik: `"Apa itu HTML?"`.
   - Biarkan suara `Fenrir` berbicara 2–3 detik, lalu tekan tombol **`Space`** (atau **`Esc`**) untuk menunjukkan audio langsung terpotong instan.
4. **Demo Keamanan HIGH-Risk + Audit Log (45 detik)**:
   - Ucapkan/ketik: `"Kirim WA ke Aldo, tes demo PBO"`.
   - Saat **modal Security Authorization Gate (HIGH RISK)** muncul, jelaskan ke dosen bahwa aksi tidak akan dieksekusi sebelum di-Approve, lalu klik **Reject**.
   - Buka layar **Security Center** untuk menunjukkan penolakan tercatat rapi di tabel **Audit Log**.

**Slide 12 (Kesimpulan & Penutup):**
> "Demikian presentasi dan demo project akhir PBO J.A.R.V.I.S dari kelompok kami. Seluruh materi wajib PBO—mulai dari enkapsulasi, inheritance, abstract class, interface, polimorfisme, JDBC `PreparedStatement`, relasi 19 tabel PostgreSQL, hingga 111 pengujian otomatis—berhasil kami terapkan dalam aplikasi nyata. Terima kasih atas perhatiannya, kami buka sesi tanya jawab. Wassalamu'alaikum warahmatullahi wabarakatuh."

---

## Cheat Sheet Tanya Jawab Dosen (Q&A)

1. **T: Di mana letak Abstract Class dan Interface di project kalian?**
   - **J**: Interface ada di `JarvisDao`, `LLMProvider`, `OSAdapter`, `SpeechToTextEngine`, `TextToSpeechEngine`, dan `NativeCredentialBackend`. Abstract Class ada di `BaseDao` (`implements JarvisDao`) dengan abstract method `tableName()` dan template method `countRows()` yang diwarisi 7 subclass DAO.
2. **T: Bagaimana mencegah SQL Injection?**
   - **J**: 100% query di 7 kelas DAO menggunakan `PreparedStatement` dengan placeholder `?` dan `try-with-resources` melalui `KoneksiDB` (HikariCP), tidak pernah menggabungkan input pengguna langsung ke string SQL.
3. **T: Tunjukkan contoh query JOIN kalian.**
   - **J**: Di `ConversationDao.searchConversations()` memakai `LEFT JOIN` antara tabel `conversations` dan `messages` untuk mencari berdasarkan judul sesi sekaligus isi pesan; serta di `MemoryDao` memakai `JOIN` antara `memories` dan `memory_embeddings`.
4. **T: Kalau tidak ada internet saat dipakai, apakah aplikasinya mati?**
   - **J**: Tidak. Mode `LOCAL` memakai Ollama lokal, `whisper.cpp` lokal sebagai fallback STT, `ConversationJournal` sebagai fallback penyimpanan percakapan, serta perintah desktop (`NaturalIntentRouter`: buka aplikasi, volume, screenshot, rekam layar, workflow) tetap berjalan 100% offline.
5. **T: Bagaimana kalian mengamankan API key agar tidak bocor di GitHub?**
   - **J**: File `.env` masuk `.gitignore`, `SecureConfigurationService` melarang penyimpanan key di file `.properties`, dan `SecretManager` menyimpannya di macOS Keychain (atau vault terenkripsi AES-256-GCM) serta menyensor token secara otomatis di log.

---

## Checklist Persiapan 15 Menit Sebelum Presentasi

- [ ] Pastikan PostgreSQL (`127.0.0.1:5433`, database `jarvis_assistant`) sudah berjalan.
- [ ] Buka project di IntelliJ IDEA, pastikan Run Configuration **`JARVIS`** memakai **Temurin JDK 21**.
- [ ] Cek **AI Config** → klik **Test** (pastikan Cloud API aktif; jika Wi-Fi ruangan bermasalah, siap pindah ke mode `LOCAL`).
- [ ] Siapkan tab file kode di IntelliJ: `JarvisCore.java`, `KoneksiDB.java`, `BaseDao.java`, `ConversationDao.java`, `AIProviderRegistry.java`, `VoiceEngineService.java`, `PermissionManager.java`.
- [ ] Siapkan video backup demo 60 detik di `~/Documents` (pakai perintah `"rekam layar"` JARVIS) untuk jaga-jaga jika proyektor atau mikrofon bermasalah.
