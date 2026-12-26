import 'dart:typed_data';

import 'package:supabase_flutter/supabase_flutter.dart';

import 'memo_store.dart';

class SupabaseMemoRepository implements MemoRepository {
  SupabaseMemoRepository(this._client);

  final SupabaseClient _client;
  Future<void>? _signingIn;

  static const fields =
      'id, body, created_at, photo_path, size_cm, design, cloud_anchor_id, font, private_only';
  static const bucket = 'memo-photos';
  static const privateBucket = 'memo-photos-private';

  Future<void> _ensureSession() async {
    if (_client.auth.currentSession != null) return;
    final pending = _signingIn ??= _client.auth.signInAnonymously().then<void>(
      (_) {},
    );
    try {
      await pending;
    } finally {
      if (identical(_signingIn, pending)) _signingIn = null;
    }
  }

  @override
  Future<void> prepare() => _ensureSession();

  @override
  Future<List<MemoNote>> mine() async {
    await _ensureSession();
    final rows = await _client
        .from('memos')
        .select(fields)
        .order('created_at', ascending: false);
    return Future.wait(rows.map(_read));
  }

  @override
  Future<List<MemoNote>> nearby(
    double latitude,
    double longitude, {
    bool anchoredOnly = false,
    bool mineOnly = false,
  }) async {
    await _ensureSession();
    final rows = await _client.rpc<List<dynamic>>(
      anchoredOnly ? 'nearby_wall_memos_v3' : 'nearby_memos',
      params: {
        'lat': latitude,
        'lng': longitude,
        if (anchoredOnly) 'mine_only': mineOnly,
      },
    );
    return Future.wait(rows.cast<Map<String, dynamic>>().map(_read));
  }

  @override
  Future<MemoNote> add(
    String text,
    Uint8List? photoBytes,
    String? photoMime, {
    String? cloudAnchorId,
    int sizeCm = 18,
    String design = 'yellow',
    String font = 'default',
    bool privateOnly = false,
  }) async {
    final parts = cloudAnchorId?.split(':');
    final geospatial =
        parts?.first == 'geo1' &&
        (parts?.length == 8 ||
            (parts?.length == 9 && parts?.last == 'terrain'));
    final position = geospatial ? null : await currentMemoPosition();
    final latitude = geospatial ? double.parse(parts![1]) : position!.latitude;
    final longitude = geospatial
        ? double.parse(parts![2])
        : position!.longitude;
    await _ensureSession();
    String? path;
    if (photoBytes != null) {
      final userId = _client.auth.currentUser!.id;
      final mime = photoMime ?? 'image/jpeg';
      final extension = switch (mime) {
        'image/png' => 'png',
        'image/webp' => 'webp',
        'image/gif' => 'gif',
        'image/heic' => 'heic',
        'image/heif' => 'heif',
        _ => 'jpg',
      };
      path = '$userId/${DateTime.now().microsecondsSinceEpoch}.$extension';
      await _client.storage
          .from(privateOnly ? privateBucket : bucket)
          .uploadBinary(
            path,
            photoBytes,
            fileOptions: FileOptions(contentType: mime),
          );
    }

    final row = await _client
        .from('memos')
        .insert({
          'body': text,
          'latitude': latitude,
          'longitude': longitude,
          'photo_path': path,
          'cloud_anchor_id': ?cloudAnchorId,
          'size_cm': sizeCm,
          'design': design,
          'font': font,
          'private_only': privateOnly,
        })
        .select(fields)
        .single();
    return _read(row);
  }

  @override
  Future<void> remove(MemoNote note) async {
    await _ensureSession();
    final row = await _client
        .from('memos')
        .delete()
        .eq('id', note.id)
        .select('photo_path, private_only')
        .maybeSingle();
    final path = row?['photo_path'] as String?;
    if (path == null) return;
    try {
      await _client.storage
          .from(row?['private_only'] == true ? privateBucket : bucket)
          .remove([path]);
    } on StorageException {
      // The memo deletion has already committed.
    }
  }

  Future<MemoNote> _read(Map<String, dynamic> row) async {
    final path = row['photo_path'] as String?;
    final privateOnly = row['private_only'] == true;
    String? photoUrl;
    if (path != null) {
      if (privateOnly) {
        try {
          photoUrl = await _client.storage
              .from(privateBucket)
              .createSignedUrl(path, 900);
        } on StorageException {
          // Preserve the memo if its image is unavailable.
        }
      } else {
        photoUrl = _client.storage.from(bucket).getPublicUrl(path);
      }
    }
    return MemoNote(
      id: row['id'] as String,
      text: row['body'] as String,
      cloudAnchorId: row['cloud_anchor_id'] as String?,
      sizeCm: row['size_cm'] as int? ?? 18,
      design: row['design'] as String? ?? 'yellow',
      createdAt: DateTime.parse(row['created_at'] as String).toLocal(),
      photoUrl: photoUrl,
      privateOnly: privateOnly,
      font: row['font'] as String? ?? 'default',
    );
  }
}
