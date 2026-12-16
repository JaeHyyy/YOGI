import 'package:flutter/material.dart';

import 'memo_store.dart';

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
                    child: Container(
                      padding: const EdgeInsets.all(14),
                      decoration: BoxDecoration(
                        color: const Color(0xFFFFF59D),
                        borderRadius: BorderRadius.circular(6),
                      ),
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
                            _formatTime(note.createdAt),
                            style: const TextStyle(
                              color: Color(0xFF757575),
                              fontSize: 11,
                            ),
                          ),
                        ],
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

  String _formatTime(DateTime t) {
    final y = t.year.toString().padLeft(4, '0');
    final m = t.month.toString().padLeft(2, '0');
    final d = t.day.toString().padLeft(2, '0');
    final h = t.hour.toString().padLeft(2, '0');
    final min = t.minute.toString().padLeft(2, '0');
    return '$y.$m.$d $h:$min';
  }
}
