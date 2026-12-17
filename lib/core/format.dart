/// Network speed in bits per second: `0 bps`, `850 Kbps`, `12.4 Mbps`, `1.1 Gbps` (1000 steps).
String formatRate(int bytesPerSecond) {
  var v = bytesPerSecond * 8.0;
  if (v < 1000) return '${v.round()} bps';
  const units = ['Kbps', 'Mbps', 'Gbps'];
  var i = -1;
  while (v >= 1000 && i < units.length - 1) {
    v /= 1000;
    i++;
  }
  return '${v >= 100 ? v.round() : v.toStringAsFixed(1)} ${units[i]}';
}
