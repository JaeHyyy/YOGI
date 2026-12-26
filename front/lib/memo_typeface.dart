import 'package:flutter/material.dart';

TextStyle memoTypeface(String font) => switch (font) {
  'serif' => const TextStyle(fontFamily: 'serif'),
  'mono' => const TextStyle(fontFamily: 'monospace'),
  'bold' => const TextStyle(fontWeight: FontWeight.w800),
  _ => const TextStyle(),
};
