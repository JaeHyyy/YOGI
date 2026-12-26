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
  final _height = TextEditingController(text: '15');
  LatLng? _myPosition;
  LatLng? _pin;
  double _bearing = 0;
  bool _locating = false;
  bool _mapReady = false;
  bool _mapMoved = false;

  @override
  void dispose() {
    _height.dispose();
    _map.dispose();
    super.dispose();
  }

  Future<void> _locate({bool automatic = false}) async {
    if (_locating) return;
    setState(() => _locating = true);
    try {
      final position = await currentMemoPosition();
      if (!mounted || !_mapReady) return;
      _myPosition = LatLng(position.latitude, position.longitude);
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

  void _select(LatLng pin) {
    final viewer = _myPosition;
    setState(() {
      _pin = pin;
      if (viewer != null) {
        _bearing = (const Distance().bearing(pin, viewer) + 360) % 360;
      }
    });
  }

  void _confirm() {
    final point = _pin;
    final height = double.tryParse(_height.text.trim().replaceAll(',', '.'));
    if (point == null ||
        height == null ||
        !height.isFinite ||
        height < 0 ||
        height > 800) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('지도에서 위치를 찍고 높이를 0~800m로 입력해주세요')),
      );
      return;
    }

    // The wall renderer uses the anchor's +Y axis as the front normal.
    // Rotate it north, then rotate clockwise by the selected bearing.
    final halfYaw = -_bearing * math.pi / 360;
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
        height,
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
                        ? '지도에서 메모를 놓을 곳을 눌러주세요'
                        : '건물 앞 지점에 메모를 띄워요. 외벽 정렬은 근사치예요.',
                  ),
                  if (pin != null) ...[
                    const SizedBox(height: 8),
                    Row(
                      children: [
                        SizedBox(
                          width: 118,
                          child: TextField(
                            controller: _height,
                            decoration: const InputDecoration(
                              labelText: '지면 위 높이',
                              suffixText: 'm',
                            ),
                            keyboardType: const TextInputType.numberWithOptions(
                              decimal: true,
                            ),
                          ),
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: Column(
                            children: [
                              Text('메모가 향하는 방향 · ${_bearing.round()}°'),
                              Slider(
                                value: _bearing,
                                min: 0,
                                max: 360,
                                onChanged: (value) =>
                                    setState(() => _bearing = value),
                              ),
                            ],
                          ),
                        ),
                      ],
                    ),
                  ],
                  FilledButton(
                    onPressed: pin == null ? null : _confirm,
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
