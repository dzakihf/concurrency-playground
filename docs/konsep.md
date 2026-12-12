# Konsep Sistem Operasi di Concurrency Playground

Dokumen ini menjelaskan konsep Sistem Operasi yang diperagakan oleh skenario Dining Philosophers dan setiap modenya di *Concurrency Playground*, beserta pemetaannya ke bab kuliah:

- **Bab 4**: Threads
- **Bab 5**: Process Scheduling
- **Bab 6**: Process Synchronization
- **Bab 7**: Deadlock

## Daftar Isi

1. [Pendahuluan](#1-pendahuluan)
2. [Peta Bab](#2-peta-bab)
3. [DiningPhilosophers](#3-diningphilosophers)
4. [Deadlock: kondisi Coffman dan penanganannya](#4-deadlock-kondisi-coffman-dan-penanganannya)
5. [Starvation](#5-starvation)
6. [Probe effect](#6-probe-effect)
7. [Kaitan dengan Bab 5: penjadwalan](#7-kaitan-dengan-bab-5-penjadwalan)
8. [Glosarium](#8-glosarium)

---

## 1. Pendahuluan

Playground ini menjalankan program konkuren sungguhan di backend Java, lalu menampilkan apa yang terjadi di browser secara visual. Beberapa hal penting:

- **Thread yang dipakai adalah *platform thread*, bukan *virtual thread*.** Satu thread Java dipetakan **1:1** ke satu *kernel thread* milik OS (model *one-to-one* di Bab 4). Penjadwalannya dilakukan oleh *scheduler* OS, sehingga interleaving yang terlihat adalah interleaving nyata, bukan simulasi.
- **Primitif sinkronisasi dibungkus (*traced*)**: lock, semaphore, kondisi, dan variabel bersama mencatat event (acquire, release, wait, dan seterusnya) ke aliran event yang dikirim ke UI.
- **Wait-for graph** dibangun dari event tersebut dan diperiksa secara berkala (kira-kira setiap 200 ms) untuk mendeteksi *deadlock*.

### Cara membaca timeline

Setiap thread punya satu lajur (*lane*). Warna segmen menunjukkan status thread:

| Warna | Status | Arti |
|-------|--------|------|
| Hijau | `RUNNING` | Thread sedang bekerja (atau siap dijadwalkan). |
| Merah | `BLOCKED` | Thread menunggu mendapatkan lock/monitor yang dipegang thread lain. |
| Kuning/amber | `WAITING` | Thread menunggu sinyal (`wait`, `await`, `acquire` semaphore, `join`) dari thread lain. |
| Abu-abu | `SLEEPING` | Thread tidur dengan batas waktu (`sleep`, penundaan yang disengaja). |

Penanda kecil di lajur menandai saat lock di-*acquire* dan di-*release*. Arahkan kursor ke segmen atau penanda untuk melihat detail event.

### Cara membaca wait-for graph

- **Node** = thread. **Edge** `A -> B` berlabel resource = "A menunggu resource yang sedang dipegang B".
- Jika graph mengandung **siklus**, thread-thread dalam siklus itu *deadlock*. Node dan edge siklus diwarnai merah saat event `DEADLOCK_DETECTED`, dan transisi animasi muncul saat `DEADLOCK_RECOVERED`.
- Deteksi dilakukan dengan mencari siklus pada graph (dengan satu instance per resource, siklus adalah syarat perlu *dan* cukup untuk deadlock). Hasilnya dibandingkan silang (*cross-check*) dengan `ThreadMXBean.findDeadlockedThreads()` milik JVM.

---

## 2. Peta Bab

| Skenario | Mode | Konsep utama | Bab |
|----------|------|--------------|-----|
| DiningPhilosophers | `NAIVE` | Deadlock, empat kondisi Coffman | 7 |
| DiningPhilosophers | `ORDERED` | Pencegahan: urutan resource global (menghancurkan *circular wait*) | 7 |
| DiningPhilosophers | `WAITER` | Pencegahan: batasi N-1 yang duduk (menghancurkan *circular wait*) | 7 |
| DiningPhilosophers | `TRY_LOCK` | Menghancurkan *hold and wait*; risiko *livelock*/*starvation* | 7, 6 |
| DiningPhilosophers | recovery `NONE` / `KILL_VICTIM` / `PREEMPT` | Deteksi dan pemulihan deadlock | 7 |
| Semua | - | Hasil berbeda tiap run karena penjadwalan OS | 4, 5 |

---

## 3. DiningPhilosophers

**Skenario:** `N` filsuf (default 5) duduk melingkar, ada satu garpu (*fork*) di antara tiap pasangan. Untuk makan, filsuf butuh **dua** garpu (kiri dan kanan). UI menampilkan meja bundar, status filsuf (*thinking*/*hungry*/*eating*), siapa memegang garpu mana, dan jumlah makan per filsuf.

### Mode `NAIVE`

- **Apa yang terlihat di UI:** semua filsuf lapar, masing-masing memegang garpu kiri dan menunggu kanan. Semua thread `BLOCKED` (merah), wait-for graph membentuk siklus merah, event `DEADLOCK_DETECTED` muncul. Penundaan sisipan di antara dua pengambilan garpu memperbesar peluang deadlock.
- **Konsep:** semua empat kondisi Coffman terpenuhi (lihat [bagian 4](#4-deadlock-kondisi-coffman-dan-penanganannya)).

```text
acquire(garpu_kiri)
acquire(garpu_kanan)   // semua menunggu di sini selamanya
makan()
```

- **Bab:** 7.

### Mode `ORDERED`

- **Konsep:** semua garpu diberi nomor, dan setiap filsuf **selalu mengambil garpu bernomor lebih kecil dulu**. Maka tidak mungkin ada siklus tunggu: *circular wait* **dihancurkan** (*deadlock prevention* dengan *resource ordering*).
- **Apa yang terlihat di UI:** tidak pernah deadlock; satu filsuf (yang garpunya "terbalik" di ujung nomor) mengambil garpu dalam urutan berbeda dari yang lain.
- **Bab:** 7.

### Mode `WAITER`

- **Konsep:** sebuah semaphore ("pelayan") hanya mengizinkan **maksimal N-1** filsuf duduk berebut garpu. Dengan `N` garpu dan paling banyak `N-1` pemakai, setidaknya satu filsuf selalu bisa mendapat kedua garpunya, sehingga siklus penuh tidak bisa terbentuk. Ini menghancurkan **circular wait**.
- **Apa yang terlihat di UI:** satu kursi selalu "tidak boleh duduk"; semua filsuf tetap makan.
- **Bab:** 7 dan 6 (memakai semaphore).

### Mode `TRY_LOCK`

- **Konsep:** filsuf mengambil garpu pertama, lalu mencoba garpu kedua dengan `tryLock`. Jika gagal, ia **melepas garpu pertama** dan menunggu jeda acak (*backoff*) sebelum mencoba lagi. Dengan demikian filsuf tidak pernah memegang satu resource sambil menunggu resource lain: **hold and wait dihancurkan**.
- **Apa yang terlihat di UI:** tidak deadlock, tetapi garpu terlihat diambil dan dilepas berulang kali; jumlah makan tidak merata. Jeda acak diperlukan: tanpa itu semua filsuf bisa mengulang pola yang sama serempak (***livelock***: sibuk tetapi tak maju). Tidak ada jaminan batas atas waktu tunggu, sehingga ada risiko *starvation* (lihat [bagian 5](#5-starvation)).
- **Bab:** 7 dan 6.

### Parameter `recovery`: `NONE`, `KILL_VICTIM`, `PREEMPT`

Pada `NAIVE` (dan mode lain yang berpotensi deadlock), deadlock yang **terdeteksi** dapat dipulihkan:

| Recovery | Aksi | Catatan |
|----------|------|---------|
| `NONE` | Tidak ada; deadlock dibiarkan | Untuk melihat deadlock apa adanya |
| `KILL_VICTIM` | Memilih satu thread korban, membatalkan pekerjaannya, dan semua lock-nya dilepas | Pekerjaan korban hilang atau diulang |
| `PREEMPT` | Mengambil paksa (*preempt*) resource dari korban, lalu korban mencoba lagi | Mirip *rollback* ringan |

Catatan implementasi: `ReentrantLock` hanya bisa dilepas oleh pemiliknya, jadi `PREEMPT` diwujudkan dengan meng-*interrupt* pemilik lock yang dipilih; pemilik itu lalu melepas lock yang dipegangnya (*rollback*) dan memintanya lagi. Bedanya dengan `KILL_VICTIM` ada pada cara memilih korban: `KILL_VICTIM` memilih thread dengan aksi selesai paling sedikit, `PREEMPT` memilih satu resource di siklus (yang pemiliknya paling sedikit bekerja).

Setelah pemulihan, event `DEADLOCK_RECOVERED` dikirim dan run berlanjut. Detail teori ada di [bagian 4.5](#45-deteksi-dan-pemulihan).

---

## 4. Deadlock: kondisi Coffman dan penanganannya

### 4.1 Empat kondisi Coffman

*Deadlock* **hanya mungkin terjadi** jika keempat kondisi berikut berlaku bersamaan:

| # | Kondisi | Arti | Dalam Dining Philosophers `NAIVE` |
|---|---------|------|-----------------------------------|
| 1 | ***Mutual exclusion*** | Resource hanya boleh dipakai satu thread pada satu waktu | Satu garpu hanya dipegang satu filsuf |
| 2 | ***Hold and wait*** | Thread memegang resource sambil menunggu resource lain | Memegang garpu kiri, menunggu kanan |
| 3 | ***No preemption*** | Resource tidak bisa diambil paksa; hanya dilepas sukarela | Garpu tidak bisa direbut dari filsuf lain |
| 4 | ***Circular wait*** | Ada rantai tunggu melingkar T0 -> T1 -> ... -> Tn -> T0 | Filsuf i menunggu garpu milik filsuf i+1 (modulo N) |

### 4.2 Perbaikan mana yang menghancurkan kondisi mana

| Perbaikan | Kondisi yang dihancurkan | Penjelasan |
|-----------|-------------------------|------------|
| `ORDERED` | **Circular wait** | Urutan global membuat rantai tunggu selalu menaik, tak bisa kembali ke awal |
| `WAITER` | **Circular wait** | Maksimal N-1 peserta, sehingga siklus penuh N filsuf tak mungkin terbentuk |
| `TRY_LOCK` | **Hold and wait** | Jika garpu kedua gagal, garpu pertama dilepas; tidak ada yang menunggu sambil memegang |
| `PREEMPT` (recovery) | **No preemption** | Resource diambil paksa dari korban |
| `KILL_VICTIM` (recovery) | Memecah siklus yang sudah terjadi | Korban dihentikan, resource-nya dilepas, siklus putus |
| *(tidak ada)* | **Mutual exclusion** | Garpu secara hakiki tak bisa dipakai bersama; kondisi ini biasanya dipertahankan |

Catatan: *mutual exclusion* jarang bisa dihancurkan, karena sebagian resource (printer, garpu, lock) memang non-*sharable*.

### 4.3 Prevention vs avoidance vs detection

| Strategi | Kapan bertindak | Ide | Contoh di playground | Kelemahan |
|----------|-----------------|-----|----------------------|-----------|
| **Prevention** (pencegahan) | Saat mendesain aturan | Pastikan minimal satu kondisi Coffman **tidak pernah** terpenuhi | `ORDERED`, `WAITER`, `TRY_LOCK` | Bisa membatasi paralelisme, atau resource kurang termanfaatkan |
| **Avoidance** (penghindaran) | Setiap permintaan resource | Sistem memutuskan secara dinamis; hanya mengabulkan jika sistem tetap dalam ***safe state*** | (teori; tidak diperagakan) | Perlu tahu kebutuhan maksimum di muka; mahal |
| **Detection and recovery** | Setelah/sementara deadlock terjadi | Biarkan terjadi, deteksi lewat graph, lalu pulihkan | `NAIVE` + `KILL_VICTIM`/`PREEMPT` | Pemulihan merugikan (kerja hilang); ada jeda deteksi |

(Pendekatan keempat, "abaikan masalah" atau *ostrich algorithm*, dipakai di banyak OS umum untuk deadlock tingkat aplikasi.)

### 4.4 Deadlock avoidance: algoritma Banker

**Safe state:** keadaan di mana ada **urutan aman** (*safe sequence*) `<P_a, P_b, ...>` sehingga setiap proses dapat menyelesaikan pekerjaannya dengan resource yang tersedia ditambah yang dilepas proses sebelumnya. Keadaan tak aman (*unsafe*) **tidak selalu** deadlock, tetapi deadlock mungkin terjadi. Avoidance menjaga sistem tetap aman: sebuah permintaan hanya dikabulkan jika keadaan setelahnya masih aman.

Struktur data (n proses, m jenis resource):

- `Available[m]`: resource yang sedang bebas
- `Max[n][m]`: kebutuhan maksimum tiap proses
- `Allocation[n][m]`: yang sedang dipegang
- `Need[n][m] = Max - Allocation`

**Algoritma keamanan (safety algorithm):**

```text
Work = Available;  Finish[i] = false untuk semua i
ulangi:
    cari i dengan Finish[i] == false DAN Need[i] <= Work
    jika ada:  Work = Work + Allocation[i];  Finish[i] = true;  catat i
    jika tidak ada: berhenti
jika semua Finish[i] == true: AMAN (urutan yang dicatat = safe sequence)
selain itu: TIDAK AMAN
```

**Contoh buku teks** (3 jenis resource A, B, C; 5 proses):

`Available = (3, 3, 2)`

| Proses | Allocation | Max | Need = Max - Allocation |
|--------|-----------|-----|-------------------------|
| P0 | (0, 1, 0) | (7, 5, 3) | (7, 4, 3) |
| P1 | (2, 0, 0) | (3, 2, 2) | (1, 2, 2) |
| P2 | (3, 0, 2) | (9, 0, 2) | (6, 0, 0) |
| P3 | (2, 1, 1) | (2, 2, 2) | (0, 1, 1) |
| P4 | (0, 0, 2) | (4, 3, 3) | (4, 3, 1) |

Langkah-langkah:

| Langkah | Pilih | Syarat `Need <= Work` | Work sebelum | Work sesudah (+ Allocation) |
|---------|-------|----------------------|--------------|------------------------------|
| 1 | P1 | (1,2,2) <= (3,3,2) ya | (3,3,2) | (5,3,2) |
| 2 | P3 | (0,1,1) <= (5,3,2) ya | (5,3,2) | (7,4,3) |
| 3 | P4 | (4,3,1) <= (7,4,3) ya | (7,4,3) | (7,4,5) |
| 4 | P0 | (7,4,3) <= (7,4,5) ya | (7,4,5) | (7,5,5) |
| 5 | P2 | (6,0,0) <= (7,5,5) ya | (7,5,5) | (10,5,7) |

Semua proses selesai, jadi sistem **aman** dengan **safe sequence** `<P1, P3, P4, P0, P2>`. (P0 tidak bisa dipilih di awal karena Need-nya (7,4,3) melebihi Work (3,3,2); P2 juga belum bisa karena butuh 6 unit A.) Urutan aman tidak harus tunggal; algoritma cukup menemukan satu. Keadaan *unsafe* terjadi bila suatu saat tidak ada proses yang `Need`-nya muat di `Work` (misalnya jika `Available` dikecilkan).

### 4.5 Deteksi dan pemulihan

**Deteksi.** Untuk resource satu-instance, cukup cari **siklus** di wait-for graph. Backend memeriksa graph kira-kira setiap **200 ms**; jika siklus yang sama terlihat pada **dua polling berturut-turut**, event `DEADLOCK_DETECTED` dikirim dan UI mewarnai siklus merah. Konfirmasi dua kali ini perlu karena *snapshot* tiap lock tidak diambil secara atomik bersamaan, sehingga satu kali pengamatan saja bisa menghasilkan *false positive* sesaat. Deteksi dibandingkan dengan `ThreadMXBean.findDeadlockedThreads()` JVM sebagai pemeriksaan silang. Untuk resource multi-instance diperlukan algoritma mirip Banker (tanpa `Max`).

Kompromi: pemeriksaan sering = overhead lebih besar tetapi deadlock cepat ketahuan; jarang = murah tetapi deadlock bertahan lebih lama.

**Pemulihan.** Dua pendekatan utama:

1. **Terminasi proses**: hentikan semua proses yang deadlock (drastis), atau satu per satu sampai siklus putus (`KILL_VICTIM`).
2. **Preemption resource**: ambil resource dari korban dan berikan ke yang lain (`PREEMPT`). Tiga isu:
   - **Pemilihan korban**: berdasarkan biaya, misalnya prioritas, lama berjalan, jumlah resource dipegang, berapa banyak yang harus diulang.
   - **Rollback**: korban dikembalikan ke keadaan aman sebelumnya (idealnya *checkpoint*), lalu dijalankan ulang.
   - **Starvation**: jika korban selalu dipilih dari proses yang sama (misalnya yang termurah), proses itu tidak pernah selesai. Solusi: sertakan **jumlah rollback** dalam biaya (bentuk *aging*).

---

## 5. Starvation

***Starvation*** (kelaparan) adalah kondisi di mana sebuah thread **menunggu tanpa batas** padahal sistem secara keseluruhan tetap berjalan. Berbeda dengan deadlock (semua anggota siklus berhenti), starvation terjadi ketika thread lain terus-menerus mendahului. Ia melanggar syarat ***bounded waiting*** pada solusi *critical section*.

| Situasi di playground | Siapa yang kelaparan | Penyebab |
|-----------------------|---------------------|----------|
| `TRY_LOCK` | Filsuf tertentu | Backoff acak tidak menjamin giliran; bisa terus kalah berebut garpu. Jika semua berulang serempak: *livelock* |
| Recovery `KILL_VICTIM` | Korban yang sama | Selalu dipilih sebagai korban |

Mengatasinya: kebijakan ***fair*** (antrian FIFO), ***aging*** (prioritas naik seiring lama menunggu), atau memasukkan riwayat korban dalam pemilihan.

***Livelock*** berbeda dari deadlock: thread tidak diblokir dan terus "bergerak" (mengambil lalu melepas garpu), tetapi tidak ada kemajuan.

---

## 6. Probe effect

***Probe effect*** adalah perubahan perilaku program akibat alat ukur/pengamatan itu sendiri. Mencatat event memakan waktu dan bisa mengubah *timing*, sehingga **race condition tersembunyi** (*Heisenbug*: bug yang hilang saat diamati).

Contoh: menambahkan `System.out.println` di antara pengambilan garpu kiri dan kanan biasanya memperlambat thread dan, karena I/O sendiri memakai lock internal, secara tak sengaja **menserialisasi** thread. Akibatnya deadlock `NAIVE` bisa jadi jauh lebih jarang muncul.

Cara playground meminimalkan probe effect:

- **Pencatatan event per thread dan tanpa lock** (*per-thread, lock-free buffer*), sehingga mencatat event tidak menambah lock baru yang bisa menyembunyikan atau menciptakan race.
- Pengiriman ke UI dilakukan oleh thread terpisah, di luar jalur kritis thread skenario.

Meskipun begitu, probe effect tidak bisa dihilangkan sepenuhnya: timing tetap sedikit berubah. Maka seberapa cepat deadlock muncul di UI sebaiknya dibaca sebagai **bukti bahwa deadlock mungkin terjadi**, bukan ukuran presisi frekuensinya.

---

## 7. Kaitan dengan Bab 5: penjadwalan

- **Platform thread 1:1 (Bab 4):** setiap thread skenario adalah *kernel thread*, jadi dijadwalkan langsung oleh *scheduler* OS ke inti CPU yang tersedia, bukan oleh JVM.
- **Context switch:** thread dihentikan lalu diganti lain karena *time slice* habis (*preemption*) atau karena thread memblokir. Titik pergantian ini **tidak dapat diprediksi** oleh program. Ini sebabnya deadlock hanya muncul pada interleaving tertentu.
- **Hasil berbeda tiap run:** urutan interleaving bergantung pada beban sistem, jumlah inti, dan timing. Karena itu deadlock `NAIVE` mungkin butuh beberapa putaran sebelum muncul.
- **Status thread dan antrean:** `RUNNING` ~ *ready/running*, `BLOCKED`/`WAITING` ~ antrean *waiting* (menunggu event/resource), `SLEEPING` ~ menunggu timer. Pada timeline Anda melihat langsung diagram status proses dari Bab 5, dalam bentuk waktu.
- **Fairness dan aging:** gagasan di penjadwalan CPU (mencegah *starvation*) kembali pada pemilihan korban deadlock.

---

## 8. Glosarium

| Istilah Indonesia | Istilah Inggris |
|-------------------|-----------------|
| Kondisi balapan | *Race condition* |
| Pembaruan hilang | *Lost update* |
| Bagian kritis | *Critical section* |
| Saling eksklusif | *Mutual exclusion* |
| Kunci | *Lock* / *mutex* |
| Semaphore (P = wait, V = signal) | *Semaphore* |
| Variabel kondisi | *Condition variable* |
| Monitor | *Monitor* |
| Operasi atomik | *Atomic operation* |
| Menunggu sibuk | *Busy waiting* |
| Penyangga terbatas | *Bounded buffer* |
| Kebuntuan | *Deadlock* |
| Memegang dan menunggu | *Hold and wait* |
| Tanpa preemption | *No preemption* |
| Menunggu melingkar | *Circular wait* |
| Graf tunggu | *Wait-for graph* |
| Pencegahan deadlock | *Deadlock prevention* |
| Penghindaran deadlock | *Deadlock avoidance* |
| Deteksi deadlock | *Deadlock detection* |
| Keadaan aman / urutan aman | *Safe state* / *safe sequence* |
| Korban | *Victim* |
| Pengembalian ke keadaan sebelumnya | *Rollback* |
| Kelaparan | *Starvation* |
| Kebuntuan hidup (sibuk tanpa kemajuan) | *Livelock* |
| Keadilan | *Fairness* |
| Penuaan (prioritas naik seiring waktu) | *Aging* |
| Efek pengamatan | *Probe effect* |
| Pengalih konteks | *Context switch* |
| Penjadwal | *Scheduler* |
| Irisan waktu | *Time slice* |
