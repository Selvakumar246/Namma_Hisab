import 'package:flutter_test/flutter_test.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import 'package:nammahisab/main.dart';

void main() {
  testWidgets('NammaHisab voice flow UI renders', (WidgetTester tester) async {
    await tester.pumpWidget(const ProviderScope(child: NammaHisabApp()));
    expect(find.text('NammaHisab'), findsOneWidget);
    await tester.pump(const Duration(milliseconds: 1600));
    await tester.pumpAndSettle();
    expect(find.text('Setting up your AI assistant'), findsOneWidget);
    expect(find.text('Download Offline AI Models'), findsOneWidget);
  });
}
