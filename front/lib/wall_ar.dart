import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import 'memo_store.dart';

class WallAr {
  static const _channel = MethodChannel('yogi/wall_ar');

  static bool get isAvailable =>
      !kIsWeb && defaultTargetPlatform == TargetPlatform.android;

  static Future<String?> place(String text) =>
      _channel.invokeMethod<String>('place', {'preview': text});

  static Future<String?> discover(List<MemoNote> notes) {
    final anchored = notes.where((note) => note.cloudAnchorId != null).toList();
    return _channel.invokeMethod<String>('discover', {
      'ids': anchored.map((note) => note.cloudAnchorId!).toList(),
      'texts': anchored.map((note) => note.text).toList(),
      'photos': anchored.map((note) => note.photoUrl ?? '').toList(),
    });
  }
}
