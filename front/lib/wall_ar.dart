import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import 'memo_store.dart';

class WallAr {
  static const _channel = MethodChannel('yogi/wall_ar');

  static bool get isAvailable =>
      !kIsWeb && defaultTargetPlatform == TargetPlatform.android;

  static Future<String?> place(
    String text,
    int sizeCm,
    String design, {
    bool building = false,
    String font = 'default',
  }) => _channel.invokeMethod<String>('place', {
    'preview': text,
    'size': sizeCm,
    'design': design,
    'building': building,
    'font': font,
  });

  static Future<String?> discover(
    List<MemoNote> notes, {
    required bool mineOnly,
    bool focused = false,
  }) {
    final anchored = notes.where((note) => note.cloudAnchorId != null).toList();
    return _channel.invokeMethod<String>('discover', {
      'ids': anchored.map((note) => note.cloudAnchorId!).toList(),
      'mineOnly': mineOnly,
      'focused': focused,
      'sizes': anchored.map((note) => note.sizeCm).toList(),
      'fonts': anchored.map((note) => note.font).toList(),
      'designs': anchored.map((note) => note.design).toList(),
      'texts': anchored.map((note) => note.text).toList(),
      'photos': anchored.map((note) => note.photoUrl ?? '').toList(),
    });
  }
}
