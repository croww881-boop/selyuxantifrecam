# SelyuxAntiFreecam

Build (butuh JDK 21 + Maven + internet untuk unduh dependency):

    mvn clean package

Hasil: `target/selyuxantifreecam.jar` (PacketEvents sudah di-shade, tidak perlu plugin lain).
Taruh di `plugins/` server Paper/Folia 1.21.x.

Kalau versi PacketEvents 2.7.0 di pom.xml sudah terlalu lama untuk versi Minecraft kamu,
WAJIB ganti `packetevents.version` ke rilis terbaru yang mendukung 1.21.11.
