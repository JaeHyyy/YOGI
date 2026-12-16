import 'package:flutter/material.dart';

import 'memo_store.dart';

class NearbyMemos extends StatelessWidget {
  const NearbyMemos({super.key, required this.result, required this.onRetry});

  final Future<List<MemoNote>> result;
  final VoidCallback onRetry;

  @override
  Widget build(BuildContext context) {
    return FutureBuilder<List<MemoNote>>(
      future: result,
      builder: (context, snapshot) {
        if (snapshot.connectionState != ConnectionState.done) {
          return const Center(child: CircularProgressIndicator());
        }
        final error = snapshot.error;
        final notes = snapshot.data ?? [];
        if (error != null || notes.isEmpty) {
          return Center(
            child: FilledButton.tonalIcon(
              onPressed: onRetry,
              icon: const Icon(Icons.refresh),
              label: Text(
                error is MemoLocationException
                    ? error.message
                    : error != null
                    ? '주변 메모를 불러올 수 없어요'
                    : '주변에 붙은 메모가 없어요',
              ),
            ),
          );
        }
        return SizedBox(
          height: 88,
          child: ListView.separated(
            scrollDirection: Axis.horizontal,
            itemCount: notes.length,
            separatorBuilder: (_, _) => const SizedBox(width: 10),
            itemBuilder: (context, index) {
              final note = notes[index];
              return Material(
                color: const Color(0xFFFFF59D),
                borderRadius: BorderRadius.circular(4),
                child: InkWell(
                  onTap: () => _openMemo(context, note),
                  child: SizedBox(
                    width: 88,
                    child: Padding(
                      padding: const EdgeInsets.all(10),
                      child: Text(
                        note.text,
                        maxLines: 3,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(color: Color(0xFF302B15)),
                      ),
                    ),
                  ),
                ),
              );
            },
          ),
        );
      },
    );
  }

  void _openMemo(BuildContext context, MemoNote note) {
    showDialog<void>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('주변 메모'),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(note.text),
              if (note.photoUrl case final String url)
                Padding(
                  padding: const EdgeInsets.only(top: 12),
                  child: Image.network(
                    url,
                    errorBuilder: (_, _, _) => const Text('사진을 불러올 수 없어요'),
                  ),
                )
              else if (note.photoBytes case final bytes?)
                Image.memory(bytes),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('닫기'),
          ),
        ],
      ),
    );
  }
}
