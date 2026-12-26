import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter_map/flutter_map.dart';
import 'package:latlong2/latlong.dart';
import 'package:url_launcher/url_launcher.dart';

import 'memo_store.dart';

class BuildingMapPage extends StatefulWidget {
  const BuildingMapPage({super.key});

  @override
  State<BuildingMapPage> createState() => _BuildingMapPageState();
}

class _BuildingMapPageState extends State<BuildingMapPage> {
  final _map = MapController();
  static const _floors = [1, 3, 5, 10, 20];
  int? _floor = 5;
  double _height = 13.5;
  LatLng? _myPosition;
  LatLng? _pin;
  LatLng? _viewpoint;
  bool _pickingViewpoint = false;
  bool _manualViewpoint = false;
  bool _locating = false;
  bool _mapReady = false;
  bool _mapMoved = false;

  @override
  void dispose() {
    _map.dispose();
    super.dispose();
  }

  Future<void> _locate({bool automatic = false}) async {
    if (_locating) return;
    setState(() => _locating = true);
    try {
      final position = await currentMemoPosition();
      if (!mounted || !_mapReady) return;
      final location = LatLng(position.latitude, position.longitude);
      setState(() {
        _myPosition = location;
        final pin = _pin;
        if (!_manualViewpoint &&
            pin != null &&
            const Distance().as(LengthUnit.Meter, pin, location) >= 5) {
          _viewpoint = location;
        }
      });
      if (!automatic || !_mapMoved) _map.move(_myPosition!, 17);
    } on MemoLocationException catch (error) {
      if (mounted && !automatic) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text(error.message)));
      }
    } finally {
      if (mounted) setState(() => _locating = false);
    }
  }

  void _select(LatLng point) {
    if (_pickingViewpoint) {
      if (const Distance().as(LengthUnit.Meter, _pin!, point) < 5) {
        ScaffoldMessenger.of(
          context,
        ).showSnackBar(const SnackBar(content: Text('메모에서 조금 떨어진 곳을 찍어주세요')));
        return;
      }
      setState(() {
        _viewpoint = point;
        _pickingViewpoint = false;
        _manualViewpoint = true;
      });
      return;
    }
    final viewer = _myPosition;
    setState(() {
      _pin = point;
      _manualViewpoint = false;
      _viewpoint =
          viewer != null &&
              const Distance().as(LengthUnit.Meter, point, viewer) >= 5
          ? viewer
          : null;
    });
  }

  Future<void> _editHeight() async {
    var input = _height.toString();
    final height = await showDialog<double>(
      context: context,
      builder: (context) => StatefulBuilder(
        builder: (context, setDialogState) {
          final value = double.tryParse(input.trim().replaceAll(',', '.'));
          final valid =
              value != null && value.isFinite && value >= 0 && value <= 800;
          return AlertDialog(
            title: const Text('높이 직접 입력'),
            content: TextFormField(
              initialValue: input,
              autofocus: true,
              keyboardType: const TextInputType.numberWithOptions(
                decimal: true,
              ),
              decoration: const InputDecoration(
                labelText: '건물 바닥에서 얼마나 위?',
                suffixText: 'm',
              ),
              onChanged: (text) => setDialogState(() => input = text),
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(context),
                child: const Text('취소'),
              ),
              FilledButton(
                onPressed: valid ? () => Navigator.pop(context, value) : null,
                child: const Text('적용'),
              ),
            ],
          );
        },
      ),
    );
    if (height == null || !mounted) return;
    setState(() {
      _floor = null;
      _height = height;
    });
  }

  void _confirm() {
    final point = _pin;
    final viewer = _viewpoint;
    if (point == null || viewer == null || _pickingViewpoint) return;
    final bearing = const Distance().bearing(point, viewer);
    // The wall renderer uses the anchor's +Y axis as the front normal.
    // Rotate it north, then rotate clockwise by the selected bearing.
    final halfYaw = -bearing * math.pi / 360;
    final x = -math.sqrt1_2 * math.cos(halfYaw);
    final y = math.sqrt1_2 * math.sin(halfYaw);
    final z = math.sqrt1_2 * math.sin(halfYaw);
    final w = math.sqrt1_2 * math.cos(halfYaw);
    Navigator.pop(
      context,
      [
        'geo1',
        point.latitude,
        point.longitude,
        _height,
        x,
        y,
        z,
        w,
        'terrain',
      ].join(':'),
    );
  }

  @override
  Widget build(BuildContext context) {
    final pin = _pin;
    final viewer = _viewpoint;
    return Scaffold(
      appBar: AppBar(
        title: const Text('지도에서 위치 지정'),
        actions: [
          IconButton(
            tooltip: '현재 위치로 이동',
            onPressed: _locating ? null : () => _locate(),
            icon: const Icon(Icons.my_location),
          ),
        ],
      ),
      body: SafeArea(
        child: Column(
          children: [
            Expanded(
              child: FlutterMap(
                mapController: _map,
                options: MapOptions(
                  initialCenter: const LatLng(37.52, 126.92),
                  initialZoom: 13,
                  maxZoom: 19,
                  onMapReady: () {
                    _mapReady = true;
                    _locate(automatic: true);
                  },
                  onPositionChanged: (_, hasGesture) {
                    if (hasGesture) _mapMoved = true;
                  },
                  onTap: (_, point) => _select(point),
                ),
                children: [
                  TileLayer(
                    urlTemplate:
                        'https://tile.openstreetmap.org/{z}/{x}/{y}.png',
                    userAgentPackageName: 'com.example.front',
                    maxNativeZoom: 19,
                  ),
                  if (pin != null && viewer != null)
                    PolylineLayer(
                      polylines: [
                        Polyline(
                          points: [pin, viewer],
                          strokeWidth: 4,
                          color: const Color(0xFF315BC5),
                        ),
                      ],
                    ),
                  if (viewer != null)
                    MarkerLayer(
                      markers: [
                        Marker(
                          point: viewer,
                          child: const Icon(
                            Icons.remove_red_eye,
                            color: Color(0xFF315BC5),
                          ),
                        ),
                      ],
                    ),
                  if (pin != null)
                    MarkerLayer(
                      markers: [
                        Marker(
                          point: pin,
                          alignment: Alignment.topCenter,
                          width: 42,
                          height: 44,
                          child: const Icon(
                            Icons.location_on,
                            size: 42,
                            color: Color(0xFFD52E4D),
                          ),
                        ),
                      ],
                    ),
                  Align(
                    alignment: Alignment.bottomRight,
                    child: Material(
                      color: Theme.of(context).colorScheme.surface,
                      child: TextButton(
                        onPressed: () => launchUrl(
                          Uri.parse('https://www.openstreetmap.org/copyright'),
                        ),
                        child: const Text('© OpenStreetMap contributors'),
                      ),
                    ),
                  ),
                ],
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 10, 16, 12),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Text(
                    pin == null
                        ? '1. 지도에서 메모를 붙일 곳을 찍어주세요'
                        : _pickingViewpoint
                        ? '3. 메모를 정면으로 보고 싶은 길이나 인도를 찍어주세요'
                        : '2. 건물 몇 층쯤에 붙일까요?',
                  ),
                  if (pin != null && !_pickingViewpoint) ...[
                    Wrap(
                      spacing: 6,
                      children: [
                        for (final floor in _floors)
                          ChoiceChip(
                            label: Text('$floor층'),
                            selected: _floor == floor,
                            onSelected: (_) => setState(() {
                              _floor = floor;
                              _height = (floor - 0.5) * 3;
                            }),
                          ),
                        ActionChip(
                          label: Text(_floor == null ? '${_height}m' : '직접 입력'),
                          onPressed: _editHeight,
                        ),
                      ],
                    ),
                    const Text('층 높이는 건물 바닥 기준의 예상값이에요.'),
                    TextButton.icon(
                      onPressed: () => setState(() => _pickingViewpoint = true),
                      icon: const Icon(Icons.remove_red_eye_outlined),
                      label: Text(
                        viewer == null ? '3. 메모를 볼 자리 찍기' : '3. 보는 자리 변경',
                      ),
                    ),
                    if (viewer != null)
                      Text(
                        _manualViewpoint
                            ? '파란 눈 표시 쪽에서 앞면이 보여요.'
                            : '지금 서 있는 곳에서 앞면이 보여요.',
                      ),
                  ],
                  if (_pickingViewpoint)
                    TextButton(
                      onPressed: () =>
                          setState(() => _pickingViewpoint = false),
                      child: const Text('방향 선택 취소'),
                    ),
                  FilledButton(
                    onPressed:
                        pin == null || viewer == null || _pickingViewpoint
                        ? null
                        : _confirm,
                    child: const Text('이 위치에 저장'),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }
}
