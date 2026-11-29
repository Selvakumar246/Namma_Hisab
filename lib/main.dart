import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'pos/pos_models.dart';
import 'voice/voice_service.dart';

class PosSnapshotNotifier extends Notifier<PosSnapshot> {
  @override
  PosSnapshot build() => const PosSnapshot();

  void updateSnapshot(PosSnapshot next) {
    state = next;
  }
}

final posSnapshotProvider = NotifierProvider<PosSnapshotNotifier, PosSnapshot>(
  PosSnapshotNotifier.new,
);

void main() {
  runApp(const ProviderScope(child: NammaHisabApp()));
}

enum AppStep {
  modelSetup,
  languageSelection,
  voiceRegistration,
  enrollmentSuccess,
  startShift,
  activeShift,
}

class NammaHisabApp extends StatelessWidget {
  const NammaHisabApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'NammaHisab',
      debugShowCheckedModeBanner: false,
      theme: ThemeData.dark().copyWith(
        scaffoldBackgroundColor: const Color(0xFF0A0F0D),
        colorScheme: const ColorScheme.dark(
          primary: Color(0xFF22C55E),
          secondary: Color(0xFF16A34A),
          surface: Color(0xFF121A17),
        ),
      ),
      home: const VoiceFlowPage(),
    );
  }
}

class VoiceFlowPage extends ConsumerStatefulWidget {
  const VoiceFlowPage({super.key});

  @override
  ConsumerState<VoiceFlowPage> createState() => _VoiceFlowPageState();
}

class _VoiceFlowPageState extends ConsumerState<VoiceFlowPage> with WidgetsBindingObserver {
  final VoiceService _voiceService = VoiceService();
  StreamSubscription<VoiceEvent>? _sub;

  AppStep _step = AppStep.modelSetup;
  int _tabIndex = 0;

  bool _modelsReady = false;
  bool _downloadingModels = false;
  double _modelProgress = 0.0;
  String _modelProgressFile = '';
  String _importPath = '';
  String? _modelError;

  bool _micGranted = false;
  bool _overlayGranted = false;
  bool _batteryIgnored = false;
  bool _notificationsGranted = true;

  bool _hasOwnerProfile = false;
  int _enrolledSamples = 0;
  bool _recordingSample = false;
  double _voiceLevel = 0.0;
  String? _enrollError;

  String _pipelineState = 'IDLE';
  String _lastTranscript = '';
  String _lastCardTitle = '';
  String? _shiftError;
  String _lastTtsResponse = '';
  double _rmsValue = 0.0;
  double _lastScore = 0.0;
  bool _vadActive = false;
  bool _foregroundListenMode = true;
  bool _pinDialogOpen = false;
  int _lastLatencyMs = 0;
  String _selectedLanguage = 'en';
  bool _showSplash = true;

  // Enrollment phrase status: 0=pending, 1=listening, 2=success, 3=failed
  List<int> _phraseStatus = [0, 0, 0];
  int _greenWordCount = 0;

  static const _languageOptions = [
    ('en', 'English', '🇬🇧'),
    ('ta', 'தமிழ் (Tamil)', '🇮🇳'),
    ('hi', 'हिन्दी (Hindi)', '🇮🇳'),
    ('kn', 'ಕನ್ನಡ (Kannada)', '🇮🇳'),
  ];

  /// Localized sample phrases for enrollment per language
  static Map<String, List<String>> get _localizedPhrases => {
    'en': [
      'Hey Hisab',
      'Hey Hisab one coffee twenty rupees',
      'Today total sales',
    ],
    'ta': [
      'Hey Hisab',
      'Hey Hisab oru coffee irupathu rooba',
      'Innaiku moththa sales evlo',
    ],
    'hi': [
      'हे हिसाब',
      'हिसाब एक कॉफी बीस रुपये',
      'आज की कुल बिक्री',
    ],
    'kn': [
      'ಹೇ ಹಿಸಾಬ್',
      'ಹಿಸಾಬ್ ಒಂದು ಕಾಫಿ ಇಪ್ಪತ್ತು ರೂಪಾಯಿ',
      'ಇಂದಿನ ಒಟ್ಟು ಮಾರಾಟ',
    ],
  };

  List<String> get _samplePhrases => _localizedPhrases[_selectedLanguage] ?? _localizedPhrases['en']!;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _initVoice();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    final inForeground = state == AppLifecycleState.resumed;
    _voiceService.setAppForeground(inForeground).catchError((_) {});
    if (inForeground) {
      _refreshPermissions();
      _refreshPosSnapshot();
    }
  }

  Future<void> _refreshPermissions() async {
    try {
      final micOk = await _voiceService.hasPermissions();
      final bg = await _voiceService.hasBackgroundPermissions();
      if (!mounted) return;
      setState(() {
        _micGranted = micOk;
        _overlayGranted = bg.overlayGranted;
        _batteryIgnored = bg.batteryIgnored;
        _notificationsGranted = bg.notificationsGranted;
      });
    } catch (_) {}
  }

  Future<void> _refreshPosSnapshot() async {
    try {
      final snap = await _voiceService.getPosSnapshot();
      if (!mounted) return;
      ref.read(posSnapshotProvider.notifier).updateSnapshot(snap);
    } catch (_) {}
  }

  Future<void> _initVoice() async {
    try {
      final micOk = await _voiceService.hasPermissions();
      final bg = await _voiceService.hasBackgroundPermissions();
      final status = await _voiceService.getModelStatus();
      final hasProfile = await _voiceService.hasOwnerProfile();
      final shiftRunning = await _voiceService.isShiftRunning();
      final savedLang = await _voiceService.getAsrLanguage();
      final snap = await _voiceService.getPosSnapshot();
      await _voiceService.setAppForeground(true);
      if (!mounted) return;
      ref.read(posSnapshotProvider.notifier).updateSnapshot(snap);
      setState(() {
        _micGranted = micOk;
        _overlayGranted = bg.overlayGranted;
        _batteryIgnored = bg.batteryIgnored;
        _notificationsGranted = bg.notificationsGranted;
        _modelsReady = status.ready;
        _importPath = status.importPath;
        _hasOwnerProfile = hasProfile;
        _selectedLanguage = savedLang;
        if (_modelsReady && _hasOwnerProfile && shiftRunning) {
          _step = AppStep.activeShift;
          _pipelineState = 'STANDBY';
        } else if (_modelsReady && _hasOwnerProfile) {
          _step = AppStep.startShift;
        } else if (_modelsReady) {
          _step = AppStep.languageSelection;
        } else {
          _step = AppStep.modelSetup;
        }
      });
      _sub = _voiceService.events.listen(_onVoiceEvent);
    } catch (_) {
      // Widget test fallback without native plugin
    }
  }

  void _onVoiceEvent(VoiceEvent event) {
    if (!mounted) return;
    if (event.type == 'pos_updated' && event.snapshot != null) {
      ref.read(posSnapshotProvider.notifier).updateSnapshot(event.snapshot!);
      return;
    }
    setState(() {
      switch (event.type) {
        case 'model_progress':
          _modelProgress = event.progress ?? _modelProgress;
          _modelProgressFile = event.file ?? '';
          break;
        case 'voice_level':
          _voiceLevel = event.level ?? 0.0;
          _rmsValue = event.rms ?? _rmsValue;
          _vadActive = event.vadActive ?? _vadActive;
          if (_recordingSample && (_vadActive || _voiceLevel > 0.14)) {
            final idx = _enrolledSamples.clamp(0, 2);
            final totalWords = _samplePhrases[idx].split(' ').length;
            if (_greenWordCount < totalWords - 1) {
              _greenWordCount++;
            }
          }
          break;
        case 'mic_telemetry':
          _voiceLevel = event.level ?? _voiceLevel;
          _rmsValue = event.rms ?? _rmsValue;
          _vadActive = event.vadActive ?? _vadActive;
          _foregroundListenMode = event.foregroundMode ?? _foregroundListenMode;
          break;
        case 'enrollment_error':
          _enrollError = event.message ?? 'Voice sample failed. Try again.';
          break;
        case 'state':
          _pipelineState = event.state ?? _pipelineState;
          if (_pipelineState == 'IDLE' && _step == AppStep.activeShift) {
            _step = AppStep.startShift;
          }
          break;
        case 'wake_word':
          break;
        case 'mic_error':
          _step = AppStep.startShift;
          _pipelineState = 'IDLE';
          _shiftError = 'Mic error: ${event.message ?? "stopped"}';
          break;
        case 'speaker_accepted':
          _lastScore = event.score ?? _lastScore;
          break;
        case 'speaker_rejected':
          _lastScore = event.score ?? _lastScore;
          _lastLatencyMs = event.latencyMs ?? _lastLatencyMs;
          break;
        case 'tts_spoken':
          _lastTtsResponse = event.text ?? '';
          break;
        case 'command':
          _lastTranscript = event.text ?? '';
          _lastCardTitle = event.cardTitle ?? '';
          _lastScore = event.score ?? _lastScore;
          _lastLatencyMs = event.latencyMs ?? 0;
          if (event.requiresPin == true && _foregroundListenMode && !_pinDialogOpen) {
            _showInAppPinDialog(event.cardSubtitle ?? 'Confirm action');
          }
          break;
      }
    });
  }

  Future<void> _showInAppPinDialog(String subtitle) async {
    _pinDialogOpen = true;
    final controller = TextEditingController();
    final submitted = await showDialog<String>(
      context: context,
      barrierDismissible: false,
      builder: (ctx) => AlertDialog(
        backgroundColor: const Color(0xFF121A17),
        title: const Text('Owner PIN Required'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(subtitle, style: const TextStyle(color: Colors.white70)),
            const SizedBox(height: 12),
            TextField(
              controller: controller,
              keyboardType: TextInputType.number,
              obscureText: true,
              maxLength: 4,
              autofocus: true,
              decoration: const InputDecoration(
                hintText: '4-digit PIN (default 1234)',
                border: OutlineInputBorder(),
              ),
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(ctx).pop(null),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(ctx).pop(controller.text),
            style: FilledButton.styleFrom(backgroundColor: const Color(0xFF16A34A)),
            child: const Text('Confirm'),
          ),
        ],
      ),
    );
    _pinDialogOpen = false;
    if (submitted != null && submitted.isNotEmpty) {
      await _voiceService.verifyOwnerPin(submitted);
    } else {
      await _voiceService.cancelPinAction();
    }
  }

  Future<void> _downloadModels() async {
    setState(() {
      _downloadingModels = true;
      _modelError = null;
      _modelProgress = 0.0;
    });
    final res = await _voiceService.downloadModels();
    final status = await _voiceService.getModelStatus();
    if (!mounted) return;
    setState(() {
      _downloadingModels = false;
      _modelsReady = status.ready && res.ok;
      if (!_modelsReady) {
        _modelError = res.error ?? 'Download incomplete or checksum failed. Retry.';
      }
    });
  }

  Future<void> _importLocalModels() async {
    setState(() {
      _downloadingModels = true;
      _modelError = null;
    });
    final res = await _voiceService.importLocalModels();
    final status = await _voiceService.getModelStatus();
    if (!mounted) return;
    setState(() {
      _downloadingModels = false;
      _modelsReady = status.ready && res.ok;
      if (!_modelsReady) {
        _modelError = res.error ?? 'Import failed. Place models in $_importPath';
      }
    });
  }

  Future<void> _enableMic() async {
    final ok = await _voiceService.requestPermissions();
    if (!mounted) return;
    setState(() => _micGranted = ok);
  }

  Future<void> _recordNextSample() async {
    final micOk = await _voiceService.hasPermissions();
    if (!micOk) {
      await _enableMic();
      return;
    }
    final sampleIdx = _enrolledSamples.clamp(0, 2);
    final totalWords = _samplePhrases[sampleIdx].split(' ').length;
    setState(() {
      _recordingSample = true;
      _enrollError = null;
      _greenWordCount = 0;
      _phraseStatus[sampleIdx] = 1; // listening
    });
    final res = await _voiceService.recordEnrollmentSample(
      _enrolledSamples,
      language: _selectedLanguage,
    );
    if (!mounted) return;

    if (!res.ok) {
      setState(() {
        _recordingSample = false;
        _voiceLevel = 0.0;
        _greenWordCount = 0;
        _phraseStatus[sampleIdx] = 3; // failed
        _enrollError = 'Try again.';
      });
      Future.delayed(const Duration(seconds: 2), () {
        if (mounted && _phraseStatus[sampleIdx] == 3) {
          setState(() => _phraseStatus[sampleIdx] = 0);
        }
      });
      return;
    }

    // Sweep words green smoothly on completion
    for (int w = _greenWordCount; w <= totalWords; w++) {
      if (!mounted) return;
      setState(() {
        _recordingSample = false;
        _voiceLevel = 0.0;
        _phraseStatus[sampleIdx] = 2; // success
        _greenWordCount = w;
      });
      await Future.delayed(const Duration(milliseconds: 55));
    }

    final nextCount = _enrolledSamples + 1;
    if (nextCount >= 3) {
      await Future.delayed(const Duration(milliseconds: 550));
      if (!mounted) return;
      final finalized = await _voiceService.finalizeEnrollment();
      if (!mounted) return;
      setState(() {
        if (finalized) {
          _enrolledSamples = 3;
          _hasOwnerProfile = true;
          _step = AppStep.enrollmentSuccess;
        } else {
          _enrolledSamples = 0;
          _greenWordCount = 0;
          _phraseStatus = [0, 0, 0];
          _enrollError = 'Voice samples did not match cleanly. Please record all 3 again.';
        }
      });
    } else {
      await Future.delayed(const Duration(milliseconds: 550));
      if (!mounted) return;
      setState(() {
        _enrolledSamples = nextCount;
        _greenWordCount = 0;
      });
      _recordNextSample();
    }
  }

  Future<void> _resetProfile() async {
    await _voiceService.resetOwnerProfile();
    if (!mounted) return;
    setState(() {
      _hasOwnerProfile = false;
      _enrolledSamples = 0;
      _phraseStatus = [0, 0, 0];
      _enrollError = null;
      _step = AppStep.languageSelection;
    });
  }

  Future<void> _startShift() async {
    try {
      setState(() => _shiftError = null);
      await _voiceService.startShift(language: _selectedLanguage);
      if (!mounted) return;
      setState(() {
        _step = AppStep.activeShift;
        _pipelineState = 'STANDBY';
      });
    } catch (e) {
      if (!mounted) return;
      setState(() => _shiftError = 'Cannot start shift: $e');
    }
  }

  Future<void> _stopShift() async {
    await _voiceService.stopShift();
    if (!mounted) return;
    setState(() {
      _step = AppStep.startShift;
      _pipelineState = 'IDLE';
      _voiceLevel = 0.0;
      _vadActive = false;
    });
  }

  // ----- Stock management methods -----
  Future<void> _showAddItemDialog() async {
    final nameCtrl = TextEditingController();
    final costCtrl = TextEditingController();
    final sellCtrl = TextEditingController();
    final stockCtrl = TextEditingController(text: '0');
    final minCtrl = TextEditingController(text: '5');
    final aliasCtrl = TextEditingController();
    final result = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: const Color(0xFF121A17),
        title: const Text('Add New Item', style: TextStyle(color: Color(0xFF4ADE80))),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              TextField(controller: nameCtrl, decoration: const InputDecoration(labelText: 'Item Name', border: OutlineInputBorder()), textCapitalization: TextCapitalization.words),
              const SizedBox(height: 10),
              TextField(controller: costCtrl, decoration: const InputDecoration(labelText: 'Cost Price (₹)', border: OutlineInputBorder()), keyboardType: TextInputType.number),
              const SizedBox(height: 10),
              TextField(controller: sellCtrl, decoration: const InputDecoration(labelText: 'Sell Price (₹)', border: OutlineInputBorder()), keyboardType: TextInputType.number),
              const SizedBox(height: 10),
              TextField(controller: stockCtrl, decoration: const InputDecoration(labelText: 'Initial Stock Qty', border: OutlineInputBorder()), keyboardType: TextInputType.number),
              const SizedBox(height: 10),
              TextField(controller: minCtrl, decoration: const InputDecoration(labelText: 'Min Stock Threshold', border: OutlineInputBorder()), keyboardType: TextInputType.number),
              const SizedBox(height: 10),
              TextField(controller: aliasCtrl, decoration: const InputDecoration(labelText: 'Aliases (comma-separated)', helperText: 'e.g. chai,tea,chay', border: OutlineInputBorder())),
            ],
          ),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('Cancel')),
          FilledButton(
            onPressed: () => Navigator.pop(ctx, true),
            style: FilledButton.styleFrom(backgroundColor: const Color(0xFF16A34A)),
            child: const Text('Add Item'),
          ),
        ],
      ),
    );
    if (result == true && nameCtrl.text.trim().isNotEmpty) {
      await _voiceService.addInventoryItem(
        name: nameCtrl.text.trim(),
        costPrice: int.tryParse(costCtrl.text) ?? 0,
        sellPrice: int.tryParse(sellCtrl.text) ?? 0,
        stockQty: int.tryParse(stockCtrl.text) ?? 0,
        minStock: int.tryParse(minCtrl.text) ?? 5,
        aliases: aliasCtrl.text.trim(),
      );
      _refreshPosSnapshot();
    }
  }

  Future<void> _showEditItemDialog(PosInventoryItem item) async {
    final nameCtrl = TextEditingController(text: item.name);
    final costCtrl = TextEditingController(text: item.costPriceRupees.toString());
    final sellCtrl = TextEditingController(text: item.sellPriceRupees.toString());
    final stockCtrl = TextEditingController(text: item.stockQty.toString());
    final minCtrl = TextEditingController(text: item.minStockThreshold.toString());
    final result = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: const Color(0xFF121A17),
        title: Text('Edit ${item.name}', style: const TextStyle(color: Color(0xFF4ADE80))),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              TextField(controller: nameCtrl, decoration: const InputDecoration(labelText: 'Item Name', border: OutlineInputBorder()), textCapitalization: TextCapitalization.words),
              const SizedBox(height: 10),
              TextField(controller: costCtrl, decoration: const InputDecoration(labelText: 'Cost Price (₹)', border: OutlineInputBorder()), keyboardType: TextInputType.number),
              const SizedBox(height: 10),
              TextField(controller: sellCtrl, decoration: const InputDecoration(labelText: 'Sell Price (₹)', border: OutlineInputBorder()), keyboardType: TextInputType.number),
              const SizedBox(height: 10),
              TextField(controller: stockCtrl, decoration: const InputDecoration(labelText: 'Stock Qty', border: OutlineInputBorder()), keyboardType: TextInputType.number),
              const SizedBox(height: 10),
              TextField(controller: minCtrl, decoration: const InputDecoration(labelText: 'Min Stock Threshold', border: OutlineInputBorder()), keyboardType: TextInputType.number),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, 'delete'),
            style: TextButton.styleFrom(foregroundColor: Colors.redAccent),
            child: const Text('Delete'),
          ),
          TextButton(onPressed: () => Navigator.pop(ctx, 'cancel'), child: const Text('Cancel')),
          FilledButton(
            onPressed: () => Navigator.pop(ctx, 'save'),
            style: FilledButton.styleFrom(backgroundColor: const Color(0xFF16A34A)),
            child: const Text('Save'),
          ),
        ],
      ),
    );
    if (result == 'delete') {
      await _voiceService.deleteInventoryItem(item.id);
      _refreshPosSnapshot();
    } else if (result == 'save') {
      await _voiceService.updateInventoryItem(
        id: item.id,
        name: nameCtrl.text.trim(),
        costPrice: int.tryParse(costCtrl.text) ?? item.costPriceRupees,
        sellPrice: int.tryParse(sellCtrl.text) ?? item.sellPriceRupees,
        stockQty: int.tryParse(stockCtrl.text) ?? item.stockQty,
        minStock: int.tryParse(minCtrl.text) ?? item.minStockThreshold,
      );
      _refreshPosSnapshot();
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _sub?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (_showSplash) {
      return _AnimatedLogoSplash(
        onFinished: () {
          if (mounted) {
            setState(() => _showSplash = false);
          }
        },
      );
    }

    final inMainTabs = _step == AppStep.startShift || _step == AppStep.activeShift;
    if (!inMainTabs) {
      return Scaffold(
        body: SafeArea(
          child: Padding(
            padding: const EdgeInsets.all(20),
            child: switch (_step) {
              AppStep.modelSetup => _buildModelSetup(),
              AppStep.languageSelection => _buildLanguageSelection(),
              AppStep.voiceRegistration => _buildVoiceRegistration(),
              AppStep.enrollmentSuccess => _buildEnrollmentSuccess(),
              _ => const SizedBox.shrink(),
            },
          ),
        ),
      );
    }

    return Scaffold(
      body: SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(20, 16, 20, 12),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              if (_step == AppStep.activeShift && _tabIndex != 0)
                Container(
                  margin: const EdgeInsets.only(bottom: 10),
                  padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                  decoration: BoxDecoration(
                    color: const Color(0xFF10241A),
                    borderRadius: BorderRadius.circular(12),
                    border: Border.all(color: const Color(0xFF1F4D34)),
                  ),
                  child: Row(
                    children: [
                      Icon(
                        Icons.mic,
                        size: 16,
                        color: _vadActive ? const Color(0xFF4ADE80) : const Color(0xFF22C55E),
                      ),
                      const SizedBox(width: 8),
                      Expanded(
                        child: Text(
                          _lastTtsResponse.isNotEmpty
                              ? _lastTtsResponse
                              : 'Shift Active • Say "Hey Hisab" or "Hisab"',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(color: Color(0xFF4ADE80), fontSize: 12, fontWeight: FontWeight.w600),
                        ),
                      ),
                    ],
                  ),
                ),
              Expanded(
                child: switch (_tabIndex) {
                  0 => _step == AppStep.activeShift ? _buildActiveShift() : _buildStartShift(),
                  1 => _buildLedgerTab(),
                  _ => _buildStockTab(),
                },
              ),
            ],
          ),
        ),
      ),
      bottomNavigationBar: NavigationBar(
        selectedIndex: _tabIndex,
        backgroundColor: const Color(0xFF0E1512),
        indicatorColor: const Color(0xFF163322),
        onDestinationSelected: (idx) {
          setState(() => _tabIndex = idx);
          _refreshPosSnapshot();
        },
        destinations: const [
          NavigationDestination(
            icon: Icon(Icons.mic_none),
            selectedIcon: Icon(Icons.mic, color: Color(0xFF4ADE80)),
            label: 'Shift Mode',
          ),
          NavigationDestination(
            icon: Icon(Icons.receipt_long_outlined),
            selectedIcon: Icon(Icons.receipt_long, color: Color(0xFF4ADE80)),
            label: 'Ledger',
          ),
          NavigationDestination(
            icon: Icon(Icons.inventory_2_outlined),
            selectedIcon: Icon(Icons.inventory_2, color: Color(0xFF4ADE80)),
            label: 'Stock',
          ),
        ],
      ),
    );
  }

  Widget _buildModelSetup() {
    final models = [
      ('Zipformer — Wake Word', _modelsReady || _modelProgress > 0.05),
      ('CAM++ — Owner Voice-Lock', _modelsReady || _modelProgress > 0.25),
      ('Silero — Speech Detection', _modelsReady || _modelProgress > 0.30),
      ('Whisper Base — Speech Recognition', _modelsReady),
    ];

    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const SizedBox(height: 16),
        Center(
          child: ClipRRect(
            borderRadius: BorderRadius.circular(18),
            child: Image.asset(
              'assets/images/nammahisab_logo.png',
              width: 72,
              height: 72,
              fit: BoxFit.cover,
            ),
          ),
        ),
        const SizedBox(height: 12),
        const Text(
          'NammaHisab',
          textAlign: TextAlign.center,
          style: TextStyle(fontSize: 28, fontWeight: FontWeight.bold, color: Color(0xFF4ADE80)),
        ),
        const SizedBox(height: 4),
        const Text(
          'Speak to Bill. Track Stock.',
          textAlign: TextAlign.center,
          style: TextStyle(color: Colors.white70),
        ),
        const SizedBox(height: 20),
        const Text(
          'Setting up your AI assistant',
          style: TextStyle(fontSize: 22, fontWeight: FontWeight.bold),
        ),
        const SizedBox(height: 4),
        const Text(
          'One-time setup. Works offline afterwards.',
          style: TextStyle(color: Colors.white60),
        ),
        const SizedBox(height: 24),
        for (final (label, done) in models) ...[
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Text(label, style: const TextStyle(fontSize: 14)),
              Icon(
                done ? Icons.check_circle_outline : Icons.download_outlined,
                size: 18,
                color: const Color(0xFF22C55E),
              ),
            ],
          ),
          const SizedBox(height: 6),
          LinearProgressIndicator(
            value: done ? 1.0 : (_downloadingModels ? _modelProgress : 0.0),
            backgroundColor: const Color(0xFF1F2937),
            color: const Color(0xFF22C55E),
          ),
          const SizedBox(height: 16),
        ],
        if (_downloadingModels && _modelProgressFile.isNotEmpty)
          Text(
            '$_modelProgressFile (${(_modelProgress * 100).toStringAsFixed(0)}%)',
            style: const TextStyle(color: Colors.white60, fontSize: 12),
          ),
        if (_modelError != null)
          Text(_modelError!, style: const TextStyle(color: Colors.redAccent)),
        const Spacer(),
        if (_modelsReady)
          FilledButton(
            onPressed: () => setState(() => _step = AppStep.languageSelection),
            style: FilledButton.styleFrom(
              backgroundColor: const Color(0xFF16A34A),
              padding: const EdgeInsets.symmetric(vertical: 16),
            ),
            child: const Text('Continue', style: TextStyle(fontSize: 16, color: Colors.white)),
          )
        else ...[
          FilledButton(
            onPressed: _downloadingModels ? null : _downloadModels,
            style: FilledButton.styleFrom(
              backgroundColor: const Color(0xFF16A34A),
              padding: const EdgeInsets.symmetric(vertical: 16),
            ),
            child: Text(
              _modelError != null ? 'Retry Download' : 'Download Offline AI Models',
              style: const TextStyle(fontSize: 16, color: Colors.white),
            ),
          ),
          const SizedBox(height: 10),
          OutlinedButton(
            onPressed: _downloadingModels ? null : _importLocalModels,
            child: const Text('Import Local Models (Dev)'),
          ),
        ],
      ],
    );
  }

  // ---- NEW: Language selection screen BEFORE voice registration ----
  Widget _buildLanguageSelection() {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            IconButton(
              icon: const Icon(Icons.arrow_back),
              onPressed: () => setState(() => _step = AppStep.modelSetup),
            ),
            const Text('Step 1 of 2', style: TextStyle(color: Colors.white70)),
          ],
        ),
        const SizedBox(height: 20),
        const Icon(Icons.language, size: 56, color: Color(0xFF4ADE80)),
        const SizedBox(height: 16),
        const Text(
          'Choose your language',
          textAlign: TextAlign.center,
          style: TextStyle(fontSize: 26, fontWeight: FontWeight.bold),
        ),
        const SizedBox(height: 8),
        const Text(
          'Your assistant will listen and speak in this language.',
          textAlign: TextAlign.center,
          style: TextStyle(color: Colors.white60),
        ),
        const SizedBox(height: 32),
        ...List.generate(_languageOptions.length, (i) {
          final (code, label, flag) = _languageOptions[i];
          final selected = _selectedLanguage == code;
          return Padding(
            padding: const EdgeInsets.only(bottom: 12),
            child: InkWell(
              borderRadius: BorderRadius.circular(14),
              onTap: () {
                setState(() => _selectedLanguage = code);
                _voiceService.saveAsrLanguage(code).catchError((_) {});
              },
              child: AnimatedContainer(
                duration: const Duration(milliseconds: 200),
                padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 16),
                decoration: BoxDecoration(
                  color: selected ? const Color(0xFF163322) : const Color(0xFF121A17),
                  borderRadius: BorderRadius.circular(14),
                  border: Border.all(
                    color: selected ? const Color(0xFF22C55E) : const Color(0xFF1F2937),
                    width: selected ? 2 : 1,
                  ),
                ),
                child: Row(
                  children: [
                    Text(flag, style: const TextStyle(fontSize: 24)),
                    const SizedBox(width: 14),
                    Expanded(
                      child: Text(
                        label,
                        style: TextStyle(
                          fontSize: 16,
                          fontWeight: selected ? FontWeight.bold : FontWeight.normal,
                          color: selected ? const Color(0xFF4ADE80) : Colors.white,
                        ),
                      ),
                    ),
                    if (selected)
                      const Icon(Icons.check_circle, color: Color(0xFF22C55E), size: 22),
                  ],
                ),
              ),
            ),
          );
        }),
        const Spacer(),
        FilledButton(
          onPressed: () async {
            await _voiceService.saveAsrLanguage(_selectedLanguage).catchError((_) {});
            if (!mounted) return;
            setState(() {
              _step = AppStep.voiceRegistration;
              _enrolledSamples = 0;
              _greenWordCount = 0;
              _phraseStatus = [0, 0, 0];
            });
          },
          style: FilledButton.styleFrom(
            backgroundColor: const Color(0xFF16A34A),
            foregroundColor: Colors.white,
            padding: const EdgeInsets.symmetric(vertical: 16),
          ),
          child: const Text('Continue to Voice Setup', style: TextStyle(fontSize: 16)),
        ),
      ],
    );
  }

  Widget _buildVoiceRegistration() {
    final sampleIdx = _enrolledSamples.clamp(0, 2);
    final ringSize = 104.0 + (_voiceLevel * 36.0);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            IconButton(
              icon: const Icon(Icons.arrow_back),
              onPressed: () => setState(() => _step = AppStep.languageSelection),
            ),
            Text('Phrase ${sampleIdx + 1} of 3', style: const TextStyle(color: Colors.white70)),
          ],
        ),
        const SizedBox(height: 12),
        const Text(
          'Set up your voice',
          style: TextStyle(fontSize: 26, fontWeight: FontWeight.bold),
        ),
        const SizedBox(height: 6),
        const Text(
          'Speak the phrase below to synchronize your voice.',
          style: TextStyle(color: Colors.white60),
        ),
        const Spacer(),
        Center(
          child: Column(
            children: [
              Container(
                width: ringSize,
                height: ringSize,
                decoration: BoxDecoration(
                  shape: BoxShape.circle,
                  color: const Color(0xFF16A34A).withValues(alpha: _recordingSample ? 0.35 : 0.18),
                  border: Border.all(
                    color: _vadActive ? const Color(0xFF4ADE80) : const Color(0xFF22C55E),
                    width: _vadActive ? 3 : 2,
                  ),
                ),
                child: Icon(
                  _micGranted ? Icons.mic : Icons.mic_off,
                  size: 48,
                  color: const Color(0xFF4ADE80),
                ),
              ),
              const SizedBox(height: 14),
              _VoiceWaveBar(level: _voiceLevel, active: _recordingSample),
            ],
          ),
        ),
        const Spacer(),
        if (!_micGranted) ...[
          FilledButton.icon(
            onPressed: _enableMic,
            icon: const Icon(Icons.mic),
            label: const Text('Enable Microphone Access'),
            style: FilledButton.styleFrom(
              backgroundColor: const Color(0xFF16A34A),
              foregroundColor: Colors.white,
              padding: const EdgeInsets.symmetric(vertical: 16),
            ),
          ),
        ] else ...[
          // Smooth animated active phrase card with word-by-word green completion
          AnimatedSwitcher(
            duration: const Duration(milliseconds: 420),
            transitionBuilder: (child, animation) {
              return FadeTransition(
                opacity: animation,
                child: SlideTransition(
                  position: Tween<Offset>(
                    begin: const Offset(0.08, 0),
                    end: Offset.zero,
                  ).animate(CurvedAnimation(parent: animation, curve: Curves.easeOutCubic)),
                  child: child,
                ),
              );
            },
            child: Container(
              key: ValueKey('phrase_${_selectedLanguage}_$sampleIdx'),
              padding: const EdgeInsets.all(18),
              decoration: BoxDecoration(
                color: const Color(0xFF121A17),
                borderRadius: BorderRadius.circular(16),
                border: Border.all(
                  color: _phraseStatus[sampleIdx] == 3
                      ? Colors.redAccent
                      : (_phraseStatus[sampleIdx] == 2 ? const Color(0xFF22C55E) : const Color(0xFF1F3A2B)),
                  width: _phraseStatus[sampleIdx] >= 2 ? 1.8 : 1.0,
                ),
              ),
              child: Column(
                children: [
                  Text(
                    _phraseStatus[sampleIdx] == 3
                        ? 'Try again'
                        : (_phraseStatus[sampleIdx] == 2
                            ? 'Matched!'
                            : (_recordingSample ? 'Listening... Speak now' : 'Say the following phrase')),
                    style: TextStyle(
                      color: _phraseStatus[sampleIdx] == 3
                          ? Colors.redAccent
                          : (_phraseStatus[sampleIdx] == 2 ? const Color(0xFF22C55E) : Colors.white60),
                      fontWeight: _phraseStatus[sampleIdx] >= 2 ? FontWeight.bold : FontWeight.normal,
                    ),
                  ),
                  const SizedBox(height: 14),
                  _buildHighlightedPhraseWords(sampleIdx),
                ],
              ),
            ),
          ),
          const SizedBox(height: 16),
          // Progress bar
          Row(
            children: List.generate(3, (i) {
              final status = _phraseStatus[i];
              Color barColor;
              if (status == 2) {
                barColor = const Color(0xFF22C55E);
              } else if (status == 3) {
                barColor = Colors.redAccent;
              } else if (i == sampleIdx && _recordingSample) {
                barColor = const Color(0xFF4ADE80);
              } else {
                barColor = const Color(0xFF374151);
              }
              return Expanded(
                child: AnimatedContainer(
                  duration: const Duration(milliseconds: 300),
                  height: 4,
                  margin: EdgeInsets.only(right: i < 2 ? 8 : 0),
                  decoration: BoxDecoration(
                    color: barColor,
                    borderRadius: BorderRadius.circular(2),
                  ),
                ),
              );
            }),
          ),
          if (_enrollError != null) ...[
            const SizedBox(height: 10),
            Text(
              _enrollError!,
              textAlign: TextAlign.center,
              style: const TextStyle(color: Colors.redAccent, fontWeight: FontWeight.w600),
            ),
          ],
          const SizedBox(height: 16),
          FilledButton(
            onPressed: _recordingSample ? null : _recordNextSample,
            style: FilledButton.styleFrom(
              backgroundColor: const Color(0xFF16A34A),
              foregroundColor: Colors.white,
              padding: const EdgeInsets.symmetric(vertical: 16),
            ),
            child: Text(
              _recordingSample
                  ? 'Listening for phrase...'
                  : (_phraseStatus[sampleIdx] == 3 ? 'Repeat Phrase' : 'Record my voice'),
              style: const TextStyle(fontSize: 16),
            ),
          ),
        ],
        const SizedBox(height: 12),
        const Row(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            Icon(Icons.verified_user_outlined, size: 16, color: Color(0xFF22C55E)),
            SizedBox(width: 6),
            Text('Your voice profile stays on your phone.', style: TextStyle(color: Colors.white60)),
          ],
        ),
      ],
    );
  }

  Widget _buildHighlightedPhraseWords(int sampleIdx) {
    final words = _samplePhrases[sampleIdx].split(' ');
    final status = _phraseStatus[sampleIdx];
    return Wrap(
      alignment: WrapAlignment.center,
      spacing: 7,
      runSpacing: 6,
      children: List.generate(words.length, (wi) {
        Color wordColor;
        if (status == 3) {
          wordColor = Colors.redAccent;
        } else if (status == 2 || (_recordingSample && wi < _greenWordCount)) {
          wordColor = const Color(0xFF22C55E);
        } else {
          wordColor = Colors.white;
        }
        return AnimatedDefaultTextStyle(
          duration: const Duration(milliseconds: 220),
          style: TextStyle(
            fontSize: 20,
            fontWeight: FontWeight.bold,
            color: wordColor,
          ),
          child: Text(words[wi]),
        );
      }),
    );
  }

  Widget _buildEnrollmentSuccess() {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const Spacer(),
        const Icon(Icons.verified_user_outlined, size: 56, color: Color(0xFF22C55E)),
        const SizedBox(height: 20),
        const Text(
          'Your voice is registered!',
          textAlign: TextAlign.center,
          style: TextStyle(fontSize: 26, fontWeight: FontWeight.bold),
        ),
        const SizedBox(height: 8),
        const Text(
          'NammaHisab is ready to recognize your voice.',
          textAlign: TextAlign.center,
          style: TextStyle(color: Colors.white60),
        ),
        const SizedBox(height: 24),
        Container(
          padding: const EdgeInsets.all(16),
          decoration: BoxDecoration(
            color: const Color(0xFF121F18),
            borderRadius: BorderRadius.circular(14),
            border: Border.all(color: const Color(0xFF1E3A2A)),
          ),
          child: Column(
            children: [
              const _CheckRow('Voice profile created (CAM++ Keystore)'),
              const SizedBox(height: 10),
              const _CheckRow('Owner Voice-Lock enabled'),
              const SizedBox(height: 10),
              _CheckRow('Language: ${_languageOptions.firstWhere((e) => e.$1 == _selectedLanguage).$2}'),
            ],
          ),
        ),
        const Spacer(),
        FilledButton(
          onPressed: () => setState(() => _step = AppStep.startShift),
          style: FilledButton.styleFrom(
            backgroundColor: const Color(0xFF16A34A),
            foregroundColor: Colors.white,
            padding: const EdgeInsets.symmetric(vertical: 16),
          ),
          child: const Text('Continue', style: TextStyle(fontSize: 16)),
        ),
      ],
    );
  }

  Widget _buildStartShift() {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Row(
              children: [
                ClipRRect(
                  borderRadius: BorderRadius.circular(8),
                  child: Image.asset(
                    'assets/images/nammahisab_logo.png',
                    width: 30,
                    height: 30,
                    fit: BoxFit.cover,
                  ),
                ),
                const SizedBox(width: 10),
                const Text(
                  'NammaHisab',
                  style: TextStyle(fontSize: 20, fontWeight: FontWeight.bold, color: Color(0xFF4ADE80)),
                ),
              ],
            ),
            IconButton(
              icon: const Icon(Icons.refresh),
              tooltip: 'Reset & Re-enroll Voice',
              onPressed: _resetProfile,
            ),
          ],
        ),
        const SizedBox(height: 12),
        if (!_overlayGranted || !_batteryIgnored || !_notificationsGranted)
          Container(
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              color: const Color(0xFF1A150E),
              borderRadius: BorderRadius.circular(12),
              border: Border.all(color: Colors.orangeAccent),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text(
                  'Allow Background & Lock-Screen Popup',
                  style: TextStyle(fontWeight: FontWeight.bold, color: Colors.orangeAccent),
                ),
                const SizedBox(height: 6),
                if (!_overlayGranted)
                  TextButton(
                    onPressed: () => _voiceService.requestOverlayPermission(),
                    child: const Text('1. Enable "Display over other apps" in Settings'),
                  ),
                if (!_batteryIgnored)
                  TextButton(
                    onPressed: () => _voiceService.requestBatteryExemption(),
                    child: const Text('2. Allow unrestricted background battery'),
                  ),
                if (!_notificationsGranted)
                  TextButton(
                    onPressed: _enableMic,
                    child: const Text('3. Allow background shift notifications'),
                  ),
              ],
            ),
          ),
        const Spacer(),
        const Icon(Icons.mic, size: 52, color: Color(0xFF22C55E)),
        const SizedBox(height: 16),
        const Text(
          'Ready for your shift?',
          textAlign: TextAlign.center,
          style: TextStyle(fontSize: 26, fontWeight: FontWeight.bold),
        ),
        const SizedBox(height: 8),
        const Text(
          'Start your assistant, lock your phone and speak naturally.',
          textAlign: TextAlign.center,
          style: TextStyle(color: Colors.white60),
        ),
        const SizedBox(height: 16),
        if (_shiftError != null) ...[
          Padding(
            padding: const EdgeInsets.only(bottom: 10),
            child: Text(_shiftError!, textAlign: TextAlign.center, style: const TextStyle(color: Colors.redAccent)),
          ),
        ],
        FilledButton(
          onPressed: _startShift,
          style: FilledButton.styleFrom(
            backgroundColor: const Color(0xFF16A34A),
            foregroundColor: Colors.white,
            padding: const EdgeInsets.symmetric(vertical: 16),
          ),
          child: const Text('Start Shift', style: TextStyle(fontSize: 16)),
        ),
        const SizedBox(height: 16),
        Container(
          padding: const EdgeInsets.all(14),
          decoration: BoxDecoration(
            color: const Color(0xFF121A17),
            borderRadius: BorderRadius.circular(12),
          ),
          child: const Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text('Try asking casually', style: TextStyle(color: Colors.white54, fontSize: 12)),
              SizedBox(height: 4),
              Text('"Hey Hisab, Ramesh took two tea and one bun"', style: TextStyle(fontWeight: FontWeight.w600)),
              SizedBox(height: 2),
              Text('"Hey Hisab, how much did I make today?"', style: TextStyle(color: Colors.white70, fontSize: 13)),
            ],
          ),
        ),
        const Spacer(),
      ],
    );
  }

  Widget _buildActiveShift() {
    final ringSize = 86.0 + (_voiceLevel * 22.0);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Row(
              children: [
                ClipRRect(
                  borderRadius: BorderRadius.circular(8),
                  child: Image.asset(
                    'assets/images/nammahisab_logo.png',
                    width: 28,
                    height: 28,
                    fit: BoxFit.cover,
                  ),
                ),
                const SizedBox(width: 8),
                const Text('NammaHisab', style: TextStyle(fontSize: 18, fontWeight: FontWeight.bold)),
              ],
            ),
            Container(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
              decoration: BoxDecoration(
                color: const Color(0xFF12281C),
                borderRadius: BorderRadius.circular(16),
              ),
              child: const Text('Shift Active', style: TextStyle(color: Color(0xFF4ADE80), fontSize: 12)),
            ),
          ],
        ),
        const SizedBox(height: 14),
        Center(
          child: Column(
            children: [
              Container(
                width: ringSize,
                height: ringSize,
                decoration: BoxDecoration(
                  shape: BoxShape.circle,
                  color: const Color(0xFF16A34A).withValues(alpha: _vadActive ? 0.35 : 0.2),
                  border: Border.all(
                    color: _vadActive ? const Color(0xFF4ADE80) : const Color(0xFF22C55E),
                    width: _vadActive ? 3 : 2,
                  ),
                ),
                child: const Icon(Icons.mic, size: 40, color: Color(0xFF4ADE80)),
              ),
              const SizedBox(height: 10),
              _VoiceWaveBar(level: _voiceLevel, active: true),
            ],
          ),
        ),
        const SizedBox(height: 12),
        Text(
          _pipelineState == 'STANDBY'
              ? (_foregroundListenMode ? 'Listening (Speak or say "Hey Hisab")' : 'Waiting for "Hey Hisab"')
              : 'Status: $_pipelineState',
          textAlign: TextAlign.center,
          style: const TextStyle(fontSize: 18, fontWeight: FontWeight.bold, color: Color(0xFF4ADE80)),
        ),
        const SizedBox(height: 4),
        Text(
          _foregroundListenMode
              ? 'Foreground Direct + KWS • Homescreen & Lockscreen use "Hey Hisab"'
              : 'Background / Lockscreen KWS • Owner Voice-Lock Enabled',
          textAlign: TextAlign.center,
          style: const TextStyle(color: Colors.white60, fontSize: 12),
        ),
        const SizedBox(height: 12),
        Expanded(
          child: ListView(
            children: [
              Container(
                padding: const EdgeInsets.all(14),
                decoration: BoxDecoration(
                  color: const Color(0xFF121A17),
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    const Text('Live Assistant', style: TextStyle(color: Colors.white54, fontSize: 12)),
                    const SizedBox(height: 8),
                    if (_lastCardTitle.isNotEmpty)
                      Padding(
                        padding: const EdgeInsets.only(bottom: 6),
                        child: Text(
                          _lastCardTitle,
                          style: const TextStyle(color: Color(0xFF4ADE80), fontWeight: FontWeight.bold, fontSize: 15),
                        ),
                      ),
                    if (_lastTranscript.isNotEmpty) ...[
                      Text('You said: "$_lastTranscript"', style: const TextStyle(color: Colors.white70, fontSize: 13)),
                      const SizedBox(height: 4),
                    ],
                    if (_lastTtsResponse.isNotEmpty) ...[
                      Container(
                        padding: const EdgeInsets.all(10),
                        decoration: BoxDecoration(
                          color: const Color(0xFF0E1814),
                          borderRadius: BorderRadius.circular(10),
                          border: Border.all(color: const Color(0xFF1B3A2A)),
                        ),
                        child: Row(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            const Icon(Icons.smart_toy, size: 18, color: Color(0xFF4ADE80)),
                            const SizedBox(width: 8),
                            Expanded(
                              child: Text(
                                _lastTtsResponse,
                                style: const TextStyle(color: Color(0xFF4ADE80), fontSize: 14),
                              ),
                            ),
                          ],
                        ),
                      ),
                    ],
                    if (_lastTranscript.isEmpty && _lastTtsResponse.isEmpty)
                      const Text('Say "Hey Hisab" or speak a command...', style: TextStyle(color: Colors.white38)),
                  ],
                ),
              ),
            ],
          ),
        ),
        const SizedBox(height: 10),
        FilledButton(
          onPressed: _stopShift,
          style: FilledButton.styleFrom(
            backgroundColor: const Color(0xFFB91C1C),
            foregroundColor: Colors.white,
            padding: const EdgeInsets.symmetric(vertical: 16),
          ),
          child: const Text('Stop Shift', style: TextStyle(fontSize: 16)),
        ),
      ],
    );
  }

  Widget _buildLedgerTab() {
    final snap = ref.watch(posSnapshotProvider);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const Text(
          'Today\'s Ledger',
          style: TextStyle(fontSize: 22, fontWeight: FontWeight.bold, color: Color(0xFF4ADE80)),
        ),
        const SizedBox(height: 12),
        Row(
          children: [
            Expanded(child: _KpiCard(title: 'Today Revenue', value: '₹${snap.todayRevenue}', accent: const Color(0xFF4ADE80))),
            const SizedBox(width: 10),
            Expanded(child: _KpiCard(title: 'Net Profit', value: '₹${snap.todayProfit}', accent: const Color(0xFF22C55E))),
          ],
        ),
        const SizedBox(height: 10),
        Row(
          children: [
            Expanded(
              child: _KpiCard(
                title: 'Cash / UPI Split',
                value: '₹${snap.cashTotal} / ₹${snap.upiTotal}',
                accent: Colors.lightBlueAccent,
              ),
            ),
            const SizedBox(width: 10),
            Expanded(
              child: _KpiCard(
                title: 'Pending Credit',
                value: '₹${snap.pendingCreditTotal}',
                accent: Colors.orangeAccent,
              ),
            ),
          ],
        ),
        if (snap.credits.isNotEmpty) ...[
          const SizedBox(height: 12),
          Wrap(
            spacing: 8,
            runSpacing: 6,
            children: snap.credits
                .map(
                  (c) => Chip(
                    backgroundColor: const Color(0xFF1A150E),
                    side: const BorderSide(color: Colors.orangeAccent),
                    label: Text('${c.name}: ₹${c.balanceRupees}', style: const TextStyle(fontSize: 12)),
                  ),
                )
                .toList(),
          ),
        ],
        const SizedBox(height: 12),
        const Text('Recent Activity', style: TextStyle(color: Colors.white60, fontSize: 13)),
        const SizedBox(height: 8),
        Expanded(
          child: snap.transactions.isEmpty
              ? const Center(child: Text('No transactions recorded yet.', style: TextStyle(color: Colors.white54)))
              : ListView.separated(
                  itemCount: snap.transactions.length,
                  separatorBuilder: (_, _) => const SizedBox(height: 8),
                  itemBuilder: (_, idx) {
                    final tx = snap.transactions[idx];
                    final modeColor = switch (tx.paymentMode) {
                      'CASH' => const Color(0xFF22C55E),
                      'UPI' => Colors.lightBlueAccent,
                      'CREDIT' => Colors.orangeAccent,
                      'SETTLEMENT' => Colors.tealAccent,
                      _ => Colors.white60,
                    };
                    return Container(
                      padding: const EdgeInsets.all(12),
                      decoration: BoxDecoration(
                        color: const Color(0xFF121A17),
                        borderRadius: BorderRadius.circular(12),
                        border: Border.all(color: const Color(0xFF1B2E24)),
                      ),
                      child: Row(
                        children: [
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(tx.summary, style: const TextStyle(fontWeight: FontWeight.w600)),
                                const SizedBox(height: 3),
                                Text(tx.itemsDesc, style: const TextStyle(color: Colors.white54, fontSize: 12)),
                              ],
                            ),
                          ),
                          Column(
                            crossAxisAlignment: CrossAxisAlignment.end,
                            children: [
                              if (tx.totalRupees > 0)
                                Text('₹${tx.totalRupees}', style: const TextStyle(fontWeight: FontWeight.bold, fontSize: 15)),
                              Container(
                                margin: const EdgeInsets.only(top: 4),
                                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
                                decoration: BoxDecoration(
                                  color: modeColor.withValues(alpha: 0.16),
                                  borderRadius: BorderRadius.circular(8),
                                ),
                                child: Text(tx.paymentMode, style: TextStyle(color: modeColor, fontSize: 10)),
                              ),
                            ],
                          ),
                        ],
                      ),
                    );
                  },
                ),
        ),
      ],
    );
  }

  Widget _buildStockTab() {
    final snap = ref.watch(posSnapshotProvider);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            const Text(
              'Inventory & Stock',
              style: TextStyle(fontSize: 22, fontWeight: FontWeight.bold, color: Color(0xFF4ADE80)),
            ),
            IconButton(
              onPressed: _showAddItemDialog,
              icon: const Icon(Icons.add_circle_outline, color: Color(0xFF4ADE80), size: 28),
              tooltip: 'Add New Item',
            ),
          ],
        ),
        const SizedBox(height: 4),
        const Text(
          'Auto-deducted on voice sales and updated on restock.',
          style: TextStyle(color: Colors.white60, fontSize: 12),
        ),
        const SizedBox(height: 14),
        Expanded(
          child: snap.inventory.isEmpty
              ? Center(
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      const Text('No items yet.', style: TextStyle(color: Colors.white54)),
                      const SizedBox(height: 10),
                      FilledButton.icon(
                        onPressed: _showAddItemDialog,
                        icon: const Icon(Icons.add),
                        label: const Text('Add First Item'),
                        style: FilledButton.styleFrom(backgroundColor: const Color(0xFF16A34A)),
                      ),
                    ],
                  ),
                )
              : ListView.separated(
                  itemCount: snap.inventory.length,
                  separatorBuilder: (_, _) => const SizedBox(height: 10),
                  itemBuilder: (_, idx) {
                    final item = snap.inventory[idx];
                    return Container(
                      padding: const EdgeInsets.all(14),
                      decoration: BoxDecoration(
                        color: const Color(0xFF121A17),
                        borderRadius: BorderRadius.circular(12),
                        border: Border.all(
                          color: item.isLowStock ? Colors.redAccent : const Color(0xFF1B3A2A),
                        ),
                      ),
                      child: Row(
                        children: [
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Row(
                                  children: [
                                    Text(item.name, style: const TextStyle(fontWeight: FontWeight.bold, fontSize: 16)),
                                    if (item.isLowStock) ...[
                                      const SizedBox(width: 8),
                                      Container(
                                        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
                                        decoration: BoxDecoration(
                                          color: Colors.redAccent.withValues(alpha: 0.2),
                                          borderRadius: BorderRadius.circular(8),
                                        ),
                                        child: const Text(
                                          'Low Stock',
                                          style: TextStyle(color: Colors.redAccent, fontSize: 11, fontWeight: FontWeight.bold),
                                        ),
                                      ),
                                    ],
                                  ],
                                ),
                                const SizedBox(height: 4),
                                Text(
                                  'Cost ₹${item.costPriceRupees} • Sell ₹${item.sellPriceRupees} • Min ${item.minStockThreshold}',
                                  style: const TextStyle(color: Colors.white60, fontSize: 12),
                                ),
                              ],
                            ),
                          ),
                          Text(
                            '${item.stockQty}',
                            style: TextStyle(
                              fontSize: 22,
                              fontWeight: FontWeight.bold,
                              color: item.isLowStock ? Colors.redAccent : const Color(0xFF4ADE80),
                            ),
                          ),
                          const SizedBox(width: 8),
                          IconButton(
                            icon: const Icon(Icons.edit_outlined, color: Colors.white54, size: 20),
                            onPressed: () => _showEditItemDialog(item),
                            tooltip: 'Edit ${item.name}',
                          ),
                        ],
                      ),
                    );
                  },
                ),
        ),
      ],
    );
  }
}

class _KpiCard extends StatelessWidget {
  final String title;
  final String value;
  final Color accent;

  const _KpiCard({
    required this.title,
    required this.value,
    required this.accent,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: const Color(0xFF121A17),
        borderRadius: BorderRadius.circular(12),
        border: Border.all(color: const Color(0xFF1B3A2A)),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(title, style: const TextStyle(color: Colors.white54, fontSize: 12)),
          const SizedBox(height: 6),
          Text(value, style: TextStyle(fontSize: 18, fontWeight: FontWeight.bold, color: accent)),
        ],
      ),
    );
  }
}

class _VoiceWaveBar extends StatelessWidget {
  final double level;
  final bool active;

  const _VoiceWaveBar({required this.level, required this.active});

  @override
  Widget build(BuildContext context) {
    const weights = [0.35, 0.60, 0.85, 1.0, 0.90, 0.70, 1.0, 0.80, 0.55, 0.35];
    final clamped = level.clamp(0.0, 1.0);
    return SizedBox(
      height: 28,
      child: Row(
        mainAxisSize: MainAxisSize.min,
        mainAxisAlignment: MainAxisAlignment.center,
        children: weights.map((w) {
          final h = active ? (6.0 + clamped * w * 22.0) : 6.0;
          return AnimatedContainer(
            duration: const Duration(milliseconds: 80),
            width: 4,
            height: h,
            margin: const EdgeInsets.symmetric(horizontal: 2.5),
            decoration: BoxDecoration(
              color: active && clamped > 0.08 ? const Color(0xFF4ADE80) : const Color(0xFF1F3A2B),
              borderRadius: BorderRadius.circular(3),
            ),
          );
        }).toList(),
      ),
    );
  }
}

class _AnimatedLogoSplash extends StatefulWidget {
  final VoidCallback onFinished;
  const _AnimatedLogoSplash({required this.onFinished});

  @override
  State<_AnimatedLogoSplash> createState() => _AnimatedLogoSplashState();
}

class _AnimatedLogoSplashState extends State<_AnimatedLogoSplash>
    with SingleTickerProviderStateMixin {
  late final AnimationController _controller;
  late final Animation<double> _scaleAnim;
  late final Animation<double> _fadeAnim;
  late final Animation<double> _textSlideAnim;
  Timer? _doneTimer;

  @override
  void initState() {
    super.initState();
    _controller = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 950),
    );
    _scaleAnim = Tween<double>(begin: 0.72, end: 1.0).animate(
      CurvedAnimation(parent: _controller, curve: Curves.easeOutBack),
    );
    _fadeAnim = Tween<double>(begin: 0.0, end: 1.0).animate(
      CurvedAnimation(parent: _controller, curve: const Interval(0.0, 0.7, curve: Curves.easeOut)),
    );
    _textSlideAnim = Tween<double>(begin: 18.0, end: 0.0).animate(
      CurvedAnimation(parent: _controller, curve: const Interval(0.25, 1.0, curve: Curves.easeOutCubic)),
    );
    _controller.forward();
    _doneTimer = Timer(const Duration(milliseconds: 1450), widget.onFinished);
  }

  @override
  void dispose() {
    _doneTimer?.cancel();
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: const Color(0xFF0A0F0D),
      body: Center(
        child: AnimatedBuilder(
          animation: _controller,
          builder: (context, _) {
            return Opacity(
              opacity: _fadeAnim.value,
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Transform.scale(
                    scale: _scaleAnim.value,
                    child: Container(
                      padding: const EdgeInsets.all(6),
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(32),
                        boxShadow: [
                          BoxShadow(
                            color: const Color(0xFF22C55E).withValues(alpha: 0.28 * _fadeAnim.value),
                            blurRadius: 36,
                            spreadRadius: 4,
                          ),
                        ],
                      ),
                      child: ClipRRect(
                        borderRadius: BorderRadius.circular(26),
                        child: Image.asset(
                          'assets/images/nammahisab_logo.png',
                          width: 128,
                          height: 128,
                          fit: BoxFit.cover,
                        ),
                      ),
                    ),
                  ),
                  const SizedBox(height: 22),
                  Transform.translate(
                    offset: Offset(0, _textSlideAnim.value),
                    child: const Column(
                      children: [
                        Text(
                          'NammaHisab',
                          style: TextStyle(
                            fontSize: 30,
                            fontWeight: FontWeight.bold,
                            letterSpacing: 0.5,
                            color: Color(0xFF4ADE80),
                          ),
                        ),
                        SizedBox(height: 6),
                        Text(
                          'Speak to Bill. Track Stock.',
                          style: TextStyle(
                            fontSize: 14,
                            color: Colors.white70,
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
            );
          },
        ),
      ),
    );
  }
}

class _CheckRow extends StatelessWidget {
  final String text;
  const _CheckRow(this.text);

  @override
  Widget build(BuildContext context) {
    return Row(
      children: [
        const Icon(Icons.check_circle_outline, size: 18, color: Color(0xFF22C55E)),
        const SizedBox(width: 8),
        Expanded(child: Text(text)),
      ],
    );
  }
}
