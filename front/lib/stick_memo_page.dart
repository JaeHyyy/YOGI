import 'dart:typed_data';
import 'dart:ui' as ui;

import 'package:flutter/material.dart';
import 'package:image_picker/image_picker.dart';

import 'building_map_page.dart';
import 'memo_store.dart';
import 'memo_typeface.dart';
import 'wall_ar.dart';

/// 포스트잇에 글/사진 붙이는 작성 화면
class StickMemoPage extends StatefulWidget {
  const StickMemoPage({super.key});

  @override
  State<StickMemoPage> createState() => _StickMemoPageState();
}

class _StickMemoPageState extends State<StickMemoPage> {
  final _textController = TextEditingController();
  final _picker = ImagePicker();
  Uint8List? _photoBytes;
  String? _photoMime;
  Uint8List? _normalPhoto;
  String? _normalMime;
  Uint8List? _stripPhoto;
  bool _saving = false;
  bool _publishing = false;
  String? _cloudAnchorId;
  int _sizeCm = 28;
  bool _building = false;
  bool _privateOnly = false;
  String _font = 'default';
  String _design = 'glass';
  bool get _strip => _design == 'strip';
  static const _designs = {
    'glass': ('글래스', Color(0xFFDDEFF5)),
    'strip': ('사진 네 컷', Color(0xFFFAF2E9)),
    'yellow': ('노랑', Color(0xFFFFE88E)),
    'mint': ('민트 잎', Color(0xFFCCF3DB)),
    'pink': ('메롱', Color(0xFFFFB4CB)),
    'blue': ('하늘 티켓', Color(0xFFD6EBFF)),
    'paper': ('줄노트', Color(0xFFFFF8EB)),
  };

  @override
  void dispose() {
    _textController.dispose();
    super.dispose();
  }

  void _selectDesign(String design) {
    if (design == _design) return;
    setState(() {
      if (design == 'strip' || _strip) {
        _sizeCm = design == 'strip' ? 15 : 28;
        if (_strip) {
          _stripPhoto = _photoBytes;
          _photoBytes = _normalPhoto;
          _photoMime = _normalMime;
        } else {
          _normalPhoto = _photoBytes;
          _normalMime = _photoMime;
          _photoBytes = _stripPhoto;
          _photoMime = _stripPhoto == null ? null : 'image/png';
        }
      }
      _design = design;
    });
  }

  Future<void> _pickStrip() async {
    try {
      final photos = await _picker.pickMultiImage(
        limit: 4,
        maxWidth: 900,
        maxHeight: 900,
        imageQuality: 85,
      );
      if (photos.isEmpty || !mounted || !_strip) return;
      final recorder = ui.PictureRecorder();
      final canvas = Canvas(recorder);
      canvas.drawColor(const Color(0xFFF9F4EF), BlendMode.src);
      for (var i = 0; i < 4; i++) {
        final frame = Rect.fromLTWH(24, 33 + i * 250, 312, 229);
        canvas.drawRect(frame, Paint()..color = const Color(0xFFE6DBD3));
        if (i >= photos.length) continue;
        final codec = await ui.instantiateImageCodec(
          await photos[i].readAsBytes(),
        );
        try {
          final image = (await codec.getNextFrame()).image;
          try {
            final fitted = applyBoxFit(
              BoxFit.cover,
              Size(image.width.toDouble(), image.height.toDouble()),
              frame.size,
            );
            canvas.drawImageRect(
              image,
              Alignment.center.inscribe(
                fitted.source,
                Offset.zero &
                    Size(image.width.toDouble(), image.height.toDouble()),
              ),
              frame,
              Paint()..filterQuality = FilterQuality.medium,
            );
          } finally {
            image.dispose();
          }
        } finally {
          codec.dispose();
        }
      }
      final picture = recorder.endRecording();
      try {
        final image = await picture.toImage(360, 1080);
        try {
          final bytes = await image.toByteData(format: ui.ImageByteFormat.png);
          if (bytes == null || !mounted || !_strip) return;
          setState(() {
            _photoBytes = bytes.buffer.asUint8List(
              bytes.offsetInBytes,
              bytes.lengthInBytes,
            );
            _photoMime = 'image/png';
          });
        } finally {
          image.dispose();
        }
      } finally {
        picture.dispose();
      }
    } catch (_) {
      if (!mounted) return;
      ScaffoldMessenger.of(context)
          .showSnackBar(const SnackBar(content: Text('사진을 불러올 수 없어요')));
    }
  }

  Future<void> _pickPhoto() async {
    // 갤러리에서 1장만 — 카메라 촬영은 나중에 AR 플로우와 합침
    final file = await _picker.pickImage(
      source: ImageSource.gallery,
      maxWidth: 1600,
      imageQuality: 85,
    );
    if (file == null) return;
    final bytes = await file.readAsBytes();
    if (!mounted) return;
    setState(() {
      _photoBytes = bytes;
      _photoMime =
          file.mimeType ??
          switch (file.name.split('.').last.toLowerCase()) {
            'png' => 'image/png',
            'webp' => 'image/webp',
            'gif' => 'image/gif',
            'heic' => 'image/heic',
            'heif' => 'image/heif',
            _ => 'image/jpeg',
          };
    });
  }

  void _clearPhoto() => setState(() => _photoBytes = null);

  Future<void> _save({bool useMap = false}) async {
    if (_saving) return;
    final text = _textController.text.trim();
    if (text.isEmpty && (!_strip || _photoBytes == null)) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(
          content: Text('메모 내용을 적어주세요'),
          behavior: SnackBarBehavior.floating,
        ),
      );
      return;
    }

    final body = text.isEmpty ? "사진 네 컷" : text;
    setState(() => _saving = true);
    try {
      if (useMap) {
        final location = await Navigator.of(context).push<String>(
          MaterialPageRoute(builder: (_) => const BuildingMapPage()),
        );
        if (!mounted) return;
        if (location == null) {
          setState(() => _saving = false);
          return;
        }
        _cloudAnchorId = location;
      } else if (WallAr.isAvailable && MemoStore.instance.repository != null) {
        _cloudAnchorId ??= await WallAr.place(
          body,
          _sizeCm,
          _design,
          building: _building,
          font: _font,
        );
        if (!mounted) return;
        if (_cloudAnchorId == null) {
          setState(() => _saving = false);
          return;
        }
      }
      setState(() => _publishing = true);
      await MemoStore.instance.add(
        text: body,
        photoBytes: _photoBytes,
        photoMime: _photoMime,
        cloudAnchorId: _cloudAnchorId,
        sizeCm: _sizeCm,
        design: _design,
        font: _font,
        privateOnly: _privateOnly,
      );
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _saving = false;
        _publishing = false;
      });
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            error is MemoLocationException
                ? error.message
                : '메모를 저장할 수 없어요. 다시 시도해주세요',
          ),
        ),
      );
      return;
    }
    if (!mounted) return;
    Navigator.of(context).pop(true); // 저장 완료
  }

  Future<void> _customSize() async {
    var value = '';
    final cm = await showDialog<int>(
      context: context,
      builder: (context) => StatefulBuilder(
        builder: (context, update) {
          final meters = double.tryParse(value.replaceAll(',', '.'));
          final valid =
              meters != null &&
              meters >= (_strip ? 0.05 : 0.18) &&
              meters <= 100;
          return AlertDialog(
            title: const Text('메모 크기'),
            content: TextField(
              autofocus: true,
              keyboardType: const TextInputType.numberWithOptions(
                decimal: true,
              ),
              decoration: InputDecoration(
                labelText: _strip ? '세로 (m)' : '한 변 (m)',
                helperText: _strip
                    ? '0.05 ~ 100 m · 가로는 세로의 ⅓'
                    : '0.18 ~ 100 m',
              ),
              onChanged: (text) => update(() => value = text.trim()),
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(context),
                child: const Text('취소'),
              ),
              FilledButton(
                onPressed: valid
                    ? () => Navigator.pop(context, (meters * 100).round())
                    : null,
                child: const Text('적용'),
              ),
            ],
          );
        },
      ),
    );
    if (cm != null && mounted) setState(() => _sizeCm = cm);
  }

  String _sizeLabel(int cm) => cm < 100 ? '$cm cm' : '${cm / 100} m';

  Widget _memoPreview(Widget child) {
    if (_design != 'glass') return child;
    return ClipRRect(
      borderRadius: BorderRadius.circular(22),
      child: Stack(
        children: [
          const Positioned.fill(
            child: DecoratedBox(
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: [
                    Color(0xFF4572EF),
                    Color(0xFF1F2437),
                    Color(0xFFE060BA),
                  ],
                ),
              ),
            ),
          ),
          BackdropFilter(
            filter: ui.ImageFilter.blur(sigmaX: 14, sigmaY: 14),
            child: child,
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: const Color(0xFF1A1A1A),
      appBar: AppBar(
        backgroundColor: Colors.transparent,
        elevation: 0,
        title: const Text('메모 붙이기'),
        bottom: _publishing
            ? const PreferredSize(
                preferredSize: Size.fromHeight(3),
                child: LinearProgressIndicator(),
              )
            : null,
        actions: [
          TextButton(
            onPressed: _saving ? null : () => _save(),
            child: Text(
              _publishing
                  ? '메모 저장 중'
                  : WallAr.isAvailable &&
                        MemoStore.instance.repository != null &&
                        _cloudAnchorId == null
                  ? '위치 고르기'
                  : '붙이기',
              style: TextStyle(
                color: _saving ? Colors.white38 : const Color(0xFFFFF59D),
                fontWeight: FontWeight.w800,
                fontSize: 16,
              ),
            ),
          ),
        ],
      ),
      body: SafeArea(
        child: ListView(
          padding: const EdgeInsets.fromLTRB(20, 8, 20, 24),
          children: [
            if (WallAr.isAvailable && MemoStore.instance.repository != null)
              SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text('멀리 있는 건물에 붙이기'),
                subtitle: const Text('야외에서 외벽이 인식되는 곳에서 사용할 수 있어요'),
                value: _building,
                onChanged: _saving || _cloudAnchorId != null
                    ? null
                    : (value) => setState(() => _building = value),
              ),
            if (_building && _cloudAnchorId == null)
              OutlinedButton.icon(
                onPressed: _saving ? null : () => _save(useMap: true),
                icon: const Icon(Icons.map_outlined),
                label: const Text('지도에서 위치 지정'),
              ),
            Text(
              _strip
                  ? '가로 × 세로 · ${_sizeLabel((_sizeCm / 3).round())} × ${_sizeLabel(_sizeCm)}'
                  : '메모 한 변 · ${_sizeLabel(_sizeCm)}',
            ),
            Wrap(
              spacing: 8,
              children: [
                for (final size
                    in (_strip
                        ? [15, 30, 60, 200, 1000, 3000]
                        : [18, 28, 40, 60, 200, 1000, 3000]))
                  ChoiceChip(
                    label: Text(_sizeLabel(size)),
                    selected: _sizeCm == size,
                    onSelected: _saving
                        ? null
                        : (_) => setState(() => _sizeCm = size),
                  ),
                ActionChip(
                  label: const Text('직접 입력'),
                  onPressed: _saving ? null : _customSize,
                ),
              ],
            ),
            const SizedBox(height: 10),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('나만 보기'),
              subtitle: const Text('내 계정에서만 이 메모와 사진을 볼 수 있어요'),
              value: _privateOnly,
              onChanged: _saving
                  ? null
                  : (value) => setState(() => _privateOnly = value),
            ),
            const Text('글씨체'),
            Wrap(
              spacing: 8,
              children: [
                for (final entry in const {
                  'default': '기본',
                  'serif': '명조',
                  'mono': '고정폭',
                  'bold': '굵게',
                }.entries)
                  ChoiceChip(
                    label: Text(entry.value, style: memoTypeface(entry.key)),
                    selected: _font == entry.key,
                    onSelected: _saving
                        ? null
                        : (_) => setState(() => _font = entry.key),
                  ),
              ],
            ),
            const SizedBox(height: 10),
            const Text('메모 디자인'),
            Wrap(
              spacing: 8,
              children: [
                for (final entry in _designs.entries)
                  ChoiceChip(
                    avatar: CircleAvatar(backgroundColor: entry.value.$2),
                    label: Text(entry.value.$1),
                    selected: _design == entry.key,
                    onSelected: _saving
                        ? null
                        : (_) => _selectDesign(entry.key),
                  ),
              ],
            ),
            const SizedBox(height: 14),
            Transform.rotate(
              angle: -0.02,
              child: _memoPreview(
                Container(
                  padding: EdgeInsets.fromLTRB(
                    20,
                    18,
                    20,
                    _design == 'pink' ? 38 : 22,
                  ),
                  decoration: BoxDecoration(
                    color: _design == 'glass' ? null : _designs[_design]!.$2,
                    gradient: _design == 'glass'
                        ? const LinearGradient(
                            begin: Alignment.topLeft,
                            end: Alignment.bottomRight,
                            colors: [Color(0x73FFFFFF), Color(0x4697ACED)],
                          )
                        : null,
                    border: _design == 'glass'
                        ? Border.all(color: const Color(0xCBFFFFFF))
                        : null,
                    borderRadius: switch (_design) {
                      'pink' => const BorderRadius.vertical(
                        top: Radius.circular(24),
                        bottom: Radius.circular(76),
                      ),
                      'mint' => const BorderRadius.only(
                        topLeft: Radius.circular(56),
                        topRight: Radius.circular(18),
                        bottomLeft: Radius.circular(24),
                        bottomRight: Radius.circular(65),
                      ),
                      'blue' => BorderRadius.circular(14),
                      'paper' => const BorderRadius.only(
                        topLeft: Radius.circular(4),
                        topRight: Radius.circular(4),
                        bottomRight: Radius.circular(22),
                      ),
                      _ => BorderRadius.circular(22),
                    },
                    boxShadow: const [
                      BoxShadow(
                        color: Color(0x66000000),
                        blurRadius: 16,
                        offset: Offset(4, 8),
                      ),
                    ],
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      Align(
                        alignment: Alignment.topCenter,
                        child: Icon(
                          switch (_design) {
                            'pink' => Icons.pets_rounded,
                            'glass' => Icons.layers_outlined,
                            'strip' => Icons.photo_library_outlined,
                            'mint' => Icons.eco_rounded,
                            'blue' => Icons.confirmation_number_outlined,
                            'paper' => Icons.notes_rounded,
                            _ => Icons.push_pin_rounded,
                          },
                          color: switch (_design) {
                            'mint' => const Color(0xFF2A7259),
                            'blue' => const Color(0xFF315E96),
                            'paper' => const Color(0xFF85654E),
                            _ => const Color(0xFFA03756),
                          },
                          size: 27,
                        ),
                      ),
                      const SizedBox(height: 8),
                      TextField(
                        controller: _textController,
                        maxLines: 8,
                        minLines: 5,
                        maxLength: 280,
                        style: memoTypeface(_font).copyWith(
                          color: _design == 'glass'
                              ? Colors.white
                              : const Color(0xFF222222),
                          fontSize: 18,
                          height: 1.4,
                          fontWeight: _font == 'bold'
                              ? FontWeight.w800
                              : FontWeight.w500,
                        ),
                        cursorColor: const Color(0xFFC62828),
                        decoration: const InputDecoration(
                          hintText: '이 자리에 남길 말을 적어봐…',
                          hintStyle: TextStyle(color: Color(0xFF9E9E9E)),
                          border: InputBorder.none,
                          counterStyle: TextStyle(color: Color(0xFF757575)),
                        ),
                      ),
                      if (_photoBytes != null) ...[
                        const SizedBox(height: 8),
                        ClipRRect(
                          borderRadius: BorderRadius.circular(4),
                          child: AspectRatio(
                            aspectRatio: _strip ? 2 / 3 : 4 / 3,
                            child: Stack(
                              fit: StackFit.expand,
                              children: [
                                Image.memory(_photoBytes!, fit: BoxFit.contain),
                                Positioned(
                                  top: 6,
                                  right: 6,
                                  child: Material(
                                    color: Colors.black54,
                                    shape: const CircleBorder(),
                                    child: InkWell(
                                      customBorder: const CircleBorder(),
                                      onTap: _clearPhoto,
                                      child: const Padding(
                                        padding: EdgeInsets.all(6),
                                        child: Icon(
                                          Icons.close,
                                          size: 18,
                                          color: Colors.white,
                                        ),
                                      ),
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ),
                      ],
                    ],
                  ),
                ),
              ),
            ),
            const SizedBox(height: 20),
            // 사진 최대 1장
            OutlinedButton.icon(
              onPressed: _saving || _photoBytes != null
                  ? null
                  : (_strip ? _pickStrip : _pickPhoto),
              icon: const Icon(Icons.add_photo_alternate_outlined),
              label: Text(
                _photoBytes == null
                    ? (_strip ? '사진 고르기 (최대 4장)' : '사진 추가 (최대 1장)')
                    : '사진이 이미 있어요',
              ),
              style: OutlinedButton.styleFrom(
                foregroundColor: const Color(0xFFFFF59D),
                side: const BorderSide(color: Color(0x66FFF59D)),
                padding: const EdgeInsets.symmetric(vertical: 14),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
