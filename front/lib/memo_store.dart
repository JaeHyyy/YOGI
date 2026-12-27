import 'package:flutter/foundation.dart';
import 'package:geolocator/geolocator.dart';

/// 카메라와 내 메모 화면이 함께 사용하는 메모.
class MemoNote {
  MemoNote({
    required this.id,
    required this.text,
    required this.createdAt,
    this.photoBytes,
    this.photoUrl,
    this.cloudAnchorId,
    this.sizeCm = 18,
    this.design = 'yellow',
    this.font = 'default',
    this.privateOnly = false,
  });

  final String id;
  final String text;
  final DateTime createdAt;
  final Uint8List? photoBytes;
  final String? photoUrl;
  final String? cloudAnchorId;
  final int sizeCm;
  final String design;
  final String font;
  final bool privateOnly;
}

abstract interface class MemoRepository {
  Future<void> prepare();
  Future<List<MemoNote>> mine();
  Future<List<MemoNote>> nearby(
    double latitude,
    double longitude, {
    bool anchoredOnly = false,
    bool mineOnly = false,
  });
  Future<MemoNote> add(
    String text,
    Uint8List? photoBytes,
    String? photoMime, {
    String? cloudAnchorId,
    int sizeCm = 18,
    String design = 'yellow',
    String font = 'default',
    bool privateOnly = false,
  });
  Future<void> remove(MemoNote note);
}

class MemoStore extends ChangeNotifier {
  MemoStore._();
  static final MemoStore instance = MemoStore._();

  MemoRepository? repository;
  final List<MemoNote> _notes = [];
  int _revision = 0;
  Future<List<MemoNote>?>? _startupNearby;
  DateTime? _startupNearbyStarted;

  List<MemoNote> get notes => List.unmodifiable(_notes);

  Future<void> refresh() async {
    final remote = repository;
    if (remote == null) return;
    final revision = ++_revision;
    final notes = await remote.mine();
    if (revision != _revision) return;
    _notes
      ..clear()
      ..addAll(notes);
    notifyListeners();
  }

  void warmNearby() {
    final remote = repository;
    if (kIsWeb || remote == null) return;
    _startupNearbyStarted = DateTime.now();
    _startupNearby = _prefetchStartupNearby(remote);
  }

  Future<List<MemoNote>?> _prefetchStartupNearby(MemoRepository remote) async {
    try {
      final permission = await Geolocator.checkPermission();
      if (permission != LocationPermission.whileInUse &&
          permission != LocationPermission.always) {
        await remote.prepare();
        return null;
      }
      return await _loadNearby(remote, anchoredOnly: true, mineOnly: false);
    } catch (_) {
      // The foreground request handles errors and can request permission.
      return null;
    }
  }

  Future<List<MemoNote>> nearby({
    bool anchoredOnly = false,
    bool mineOnly = false,
  }) async {
    final remote = repository;
    if (remote == null) return notes;
    final prefetched = _startupNearby;
    final started = _startupNearbyStarted;
    if (anchoredOnly && !mineOnly && prefetched != null && started != null) {
      final revision = _revision;
      _startupNearby = null;
      if (DateTime.now().difference(started).abs() <=
          const Duration(seconds: 20)) {
        final found = await prefetched;
        if (found != null && revision == _revision) return found;
      }
    }
    return _loadNearby(remote, anchoredOnly: anchoredOnly, mineOnly: mineOnly);
  }

  Future<List<MemoNote>> _loadNearby(
    MemoRepository remote, {
    required bool anchoredOnly,
    required bool mineOnly,
  }) async {
    final timer = Stopwatch()..start();
    late Position position;
    late int locationMs;
    late int authMs;
    await Future.wait<void>([
      _nearbyPosition().then<void>((result) {
        position = result;
        locationMs = timer.elapsedMilliseconds;
      }),
      remote.prepare().then<void>((_) {
        authMs = timer.elapsedMilliseconds;
      }),
    ]);
    final startedRequest = timer.elapsedMilliseconds;
    final found = await remote.nearby(
      position.latitude,
      position.longitude,
      anchoredOnly: anchoredOnly,
      mineOnly: mineOnly,
    );
    debugPrint(
      'YOGI nearby: location ${locationMs}ms, auth ${authMs}ms, '
      'query and photos ${timer.elapsedMilliseconds - startedRequest}ms, ${found.length} memos',
    );
    return found;
  }

  Future<void> add({
    required String text,
    Uint8List? photoBytes,
    String? photoMime,
    String? cloudAnchorId,
    int sizeCm = 18,
    String design = 'yellow',
    String font = 'default',
    bool privateOnly = false,
  }) async {
    final now = DateTime.now();
    final remote = repository;
    final note = remote == null
        ? MemoNote(
            id: now.microsecondsSinceEpoch.toString(),
            text: text.trim(),
            createdAt: now,
            photoBytes: photoBytes,
            sizeCm: sizeCm,
            design: design,
            font: font,
            privateOnly: privateOnly,
          )
        : await remote.add(
            text.trim(),
            photoBytes,
            photoMime,
            cloudAnchorId: cloudAnchorId,
            sizeCm: sizeCm,
            design: design,
            font: font,
            privateOnly: privateOnly,
          );
    _revision++;
    _startupNearby = null;
    _notes.removeWhere((existing) => existing.id == note.id);
    _notes.insert(0, note);
    notifyListeners();
  }

  Future<void> remove(MemoNote note) async {
    await repository?.remove(note);
    _revision++;
    _startupNearby = null;
    _notes.removeWhere((existing) => existing.id == note.id);
    notifyListeners();
  }
}

class MemoLocationException implements Exception {
  const MemoLocationException(this.message);
  final String message;
}

Future<Position>? _pendingNearbyPosition;
Position? _recentNearbyPosition;

Future<Position> _nearbyPosition() async {
  final cached = _recentNearbyPosition;
  if (cached != null &&
      cached.accuracy <= 30 &&
      DateTime.now().difference(cached.timestamp).abs() <=
          const Duration(seconds: 5) &&
      await Geolocator.isLocationServiceEnabled()) {
    final permission = await Geolocator.checkPermission();
    if (permission == LocationPermission.always ||
        permission == LocationPermission.whileInUse) {
      return cached;
    }
  }
  final pending = _pendingNearbyPosition ??= currentMemoPosition();
  try {
    return _recentNearbyPosition = await pending;
  } finally {
    if (identical(_pendingNearbyPosition, pending)) {
      _pendingNearbyPosition = null;
    }
  }
}

Future<Position> currentMemoPosition() async {
  if (!kIsWeb) {
    if (!await Geolocator.isLocationServiceEnabled()) {
      throw const MemoLocationException('휴대폰의 위치 서비스를 켜주세요');
    }
    var permission = await Geolocator.checkPermission();
    if (permission == LocationPermission.denied) {
      permission = await Geolocator.requestPermission();
    }
    if (permission == LocationPermission.deniedForever ||
        permission == LocationPermission.denied) {
      throw const MemoLocationException('설정에서 YOGI의 위치 접근을 허용해주세요');
    }
  }
  try {
    return await Geolocator.getCurrentPosition(
      locationSettings: const LocationSettings(
        accuracy: LocationAccuracy.high,
        timeLimit: Duration(seconds: 15),
      ),
    );
  } catch (_) {
    throw const MemoLocationException(
      '현재 위치를 확인할 수 없어요. 위치 권한을 확인하고 다시 시도해주세요',
    );
  }
}
