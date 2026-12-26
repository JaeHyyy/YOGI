import 'package:flutter/material.dart';

import 'memo_store.dart';
import 'memo_typeface.dart';
import 'wall_ar.dart';

/// 내가 붙인 메모 목록
class MyMemosPage extends StatefulWidget {
  const MyMemosPage({super.key});

  @override
  State<MyMemosPage> createState() => _MyMemosPageState();
}

class _MyMemosPageState extends State<MyMemosPage> {
  late Future<void> _load;

  @override
  void initState() {
    super.initState();
    _load = MemoStore.instance.refresh();
  }

  @override
  Widget build(BuildContext context) {
    final store = MemoStore.instance;

    return Scaffold(
      backgroundColor: const Color(0xFF1A1A1A),
      appBar: AppBar(
        backgroundColor: Colors.transparent,
        elevation: 0,
        title: const Text('내 메모'),
      ),
      body: FutureBuilder<void>(
        future: _load,
        builder: (context, snapshot) {
          if (snapshot.connectionState != ConnectionState.done) {
            return const Center(child: CircularProgressIndicator());
          }
          if (snapshot.hasError) {
            return Center(
              child: TextButton(
                onPressed: () => setState(() => _load = store.refresh()),
                child: const Text('내 메모 다시 불러오기'),
              ),
            );
          }
          return AnimatedBuilder(
            animation: store,
            builder: (context, _) {
              final notes = store.notes;
              if (notes.isEmpty) {
                return Center(
                  child: Text(
                    '아직 붙인 메모가 없어요',
                    style: TextStyle(
                      color: Colors.white.withValues(alpha: 0.55),
                    ),
                  ),
                );
              }

              return ListView.separated(
                padding: const EdgeInsets.fromLTRB(16, 8, 16, 24),
                itemCount: notes.length,
                separatorBuilder: (_, _) => const SizedBox(height: 12),
                itemBuilder: (context, index) {
                  final note = notes[index];
                  return Dismissible(
                    key: ValueKey(note.id),
                    direction: DismissDirection.endToStart,
                    background: Container(
                      alignment: Alignment.centerRight,
                      padding: const EdgeInsets.only(right: 20),
                      decoration: BoxDecoration(
                        color: Colors.red.shade800,
                        borderRadius: BorderRadius.circular(8),
                      ),
                      child: const Icon(
                        Icons.delete_outline,
                        color: Colors.white,
                      ),
                    ),
                    confirmDismiss: (_) async {
                      try {
                        await store.remove(note);
                      } catch (_) {
                        if (context.mounted) {
                          ScaffoldMessenger.of(context).showSnackBar(
                            const SnackBar(content: Text('메모를 삭제할 수 없어요')),
                          );
                        }
                      }
                      return false;
                    },
                    child: Hero(
                      tag: 'my-memo-${note.id}',
                      child: Material(
                        color: _memoColor(note.design),
                        borderRadius: BorderRadius.circular(16),
                        clipBehavior: Clip.antiAlias,
                        child: InkWell(
                          onTap: () => Navigator.of(context).push(
                            MaterialPageRoute<void>(
                              builder: (_) => _MyMemoDetail(note: note),
                            ),
                          ),
                          child: Padding(
                            padding: const EdgeInsets.all(14),
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  note.text,
                                  style: const TextStyle(
                                    color: Color(0xFF222222),
                                    fontSize: 16,
                                    height: 1.35,
                                  ),
                                ),
                                if (note.photoBytes != null ||
                                    note.photoUrl != null) ...[
                                  const SizedBox(height: 10),
                                  ClipRRect(
                                    borderRadius: BorderRadius.circular(4),
                                    child: note.photoUrl != null
                                        ? Image.network(
                                            note.photoUrl!,
                                            height: 140,
                                            width: double.infinity,
                                            fit: BoxFit.contain,
                                            errorBuilder: (_, _, _) =>
                                                const SizedBox.shrink(),
                                          )
                                        : Image.memory(
                                            note.photoBytes!,
                                            height: 140,
                                            width: double.infinity,
                                            fit: BoxFit.contain,
                                          ),
                                  ),
                                ],
                                const SizedBox(height: 8),
                                Text(
                                  _memoDate(note.createdAt),
                                  style: const TextStyle(
                                    color: Color(0xFF757575),
                                    fontSize: 11,
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ),
                      ),
                    ),
                  );
                },
              );
            },
          );
        },
      ),
    );
  }
}

class _MyMemoDetail extends StatefulWidget {
  const _MyMemoDetail({required this.note});

  final MemoNote note;

  @override
  State<_MyMemoDetail> createState() => _MyMemoDetailState();
}

class _MyMemoDetailState extends State<_MyMemoDetail> {
  bool _opening = false;
  bool _deleting = false;

  Future<void> _delete() async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('메모를 삭제할까요?'),
        content: const Text('이 메모가 내 메모와 붙여둔 자리에서 사라져요.'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('취소'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('삭제'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted || _deleting) return;
    setState(() => _deleting = true);
    try {
      await MemoStore.instance.remove(widget.note);
      if (mounted) Navigator.of(context).pop();
    } catch (_) {
      if (!mounted) return;
      setState(() => _deleting = false);
      ScaffoldMessenger.of(context)
          .showSnackBar(const SnackBar(content: Text('메모를 삭제할 수 없어요')));
    }
  }

  Future<void> _findMemo() async {
    if (_opening) return;
    setState(() => _opening = true);
    try {
      await WallAr.discover([widget.note], mineOnly: true, focused: true);
    } catch (_) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(content: Text('카메라를 열 수 없어요. 다시 시도해주세요')),
        );
      }
    } finally {
      if (mounted) setState(() => _opening = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final note = widget.note;
    final canFind =
        WallAr.isAvailable && note.cloudAnchorId?.isNotEmpty == true;
    final hasPhoto = note.photoBytes != null || note.photoUrl != null;
    final colors = Theme.of(context).colorScheme;
    return Scaffold(
      backgroundColor: const Color(0xFF181820),
      appBar: AppBar(
        backgroundColor: Colors.transparent,
        title: const Text('내 메모'),
        actions: [
          IconButton(
            tooltip: '메모 삭제',
            onPressed: _deleting ? null : _delete,
            icon: const Icon(Icons.delete_outline),
          ),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(18, 8, 18, 24),
        children: [
          Hero(
            tag: 'my-memo-${note.id}',
            child: Material(
              color: _memoColor(note.design),
              borderRadius: BorderRadius.circular(24),
              clipBehavior: Clip.antiAlias,
              child: Padding(
                padding: const EdgeInsets.all(22),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    Text(
                      note.text,
                      style: memoTypeface(note.font).copyWith(
                        color: const Color(0xFF282235),
                        fontSize: 23,
                        height: 1.45,
                      ),
                    ),
                    if (hasPhoto) ...[
                      const SizedBox(height: 18),
                      TweenAnimationBuilder<double>(
                        tween: Tween(
                          begin:
                              note.design == 'strip' &&
                                  !MediaQuery.disableAnimationsOf(context)
                              ? 0.0
                              : 1.0,
                          end: 1.0,
                        ),
                        duration: const Duration(milliseconds: 420),
                        curve: Curves.easeOutCubic,
                        builder: (_, value, child) => ClipRect(
                          child: Align(
                            alignment: Alignment.topCenter,
                            heightFactor: value,
                            child: child,
                          ),
                        ),
                        child: ConstrainedBox(
                          constraints: BoxConstraints(
                            maxHeight: note.design == 'strip' ? 550 : 420,
                          ),
                          child: note.photoUrl != null
                              ? Image.network(
                                  note.photoUrl!,
                                  fit: BoxFit.contain,
                                  errorBuilder: (_, _, _) => const Text(
                                    '사진을 불러올 수 없어요',
                                    style: TextStyle(color: Color(0xFF544757)),
                                  ),
                                )
                              : Image.memory(
                                  note.photoBytes!,
                                  fit: BoxFit.contain,
                                ),
                        ),
                      ),
                    ],
                    const SizedBox(height: 20),
                    Text(
                      '${_memoDate(note.createdAt)}에 붙였어요${note.privateOnly ? ' · 나만 보기' : ''}',
                      style: const TextStyle(
                        color: Color(0xFF534858),
                        fontSize: 13,
                        fontWeight: FontWeight.w500,
                      ),
                    ),
                  ],
                ),
              ),
            ),
          ),
          if (canFind) ...[
            const SizedBox(height: 16),
            FilledButton.icon(
              onPressed: _opening ? null : _findMemo,
              icon: const Icon(Icons.view_in_ar_outlined),
              label: Text(_opening ? '카메라 여는 중' : '붙인 자리에서 보기'),
            ),
          ] else ...[
            const SizedBox(height: 14),
            Text(
              note.cloudAnchorId == null
                  ? '카메라로 볼 수 있는 위치가 저장되지 않았어요'
                  : 'Android 앱에서 붙인 자리를 볼 수 있어요',
              style: TextStyle(color: colors.onSurfaceVariant),
            ),
          ],
        ],
      ),
    );
  }
}

Color _memoColor(String design) => switch (design) {
  'glass' => const Color(0xFFE0EFF7),
  'strip' => const Color(0xFFF9F4EF),
  'mint' => const Color(0xFFC1EDD7),
  'pink' => const Color(0xFFFFB4CB),
  'blue' => const Color(0xFFCBE1FF),
  'paper' => const Color(0xFFFFF6E5),
  _ => const Color(0xFFFFE88E),
};

String _memoDate(DateTime time) {
  final local = time.toLocal();
  return '${local.year}년 ${local.month}월 ${local.day}일';
}
