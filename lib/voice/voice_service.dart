import 'dart:async';
import 'package:flutter/services.dart';
import '../pos/pos_models.dart';

class ModelStatus {
  final bool ready;
  final int downloadedBytes;
  final int totalBytes;
  final String importPath;

  const ModelStatus({
    required this.ready,
    required this.downloadedBytes,
    required this.totalBytes,
    required this.importPath,
  });

  factory ModelStatus.fromMap(Map<dynamic, dynamic> map) {
    return ModelStatus(
      ready: map['ready'] as bool? ?? false,
      downloadedBytes: (map['downloadedBytes'] as num?)?.toInt() ?? 0,
      totalBytes: (map['totalBytes'] as num?)?.toInt() ?? 0,
      importPath: map['importPath'] as String? ?? '',
    );
  }
}

class BackgroundPermissions {
  final bool overlayGranted;
  final bool batteryIgnored;
  final bool notificationsGranted;

  const BackgroundPermissions({
    required this.overlayGranted,
    required this.batteryIgnored,
    required this.notificationsGranted,
  });

  factory BackgroundPermissions.fromMap(Map<dynamic, dynamic> map) {
    return BackgroundPermissions(
      overlayGranted: map['overlayGranted'] as bool? ?? false,
      batteryIgnored: map['batteryIgnored'] as bool? ?? false,
      notificationsGranted: map['notificationsGranted'] as bool? ?? true,
    );
  }
}

class ModelActionResult {
  final bool ok;
  final String? error;

  const ModelActionResult({
    required this.ok,
    this.error,
  });

  factory ModelActionResult.fromDynamic(dynamic res) {
    if (res is bool) {
      return ModelActionResult(ok: res);
    }
    if (res is Map) {
      return ModelActionResult(
        ok: res['ok'] as bool? ?? false,
        error: res['error'] as String?,
      );
    }
    return const ModelActionResult(ok: false, error: 'Unknown model setup error');
  }
}

class EnrollmentSampleResult {
  final bool ok;
  final String transcript;
  final String? error;

  const EnrollmentSampleResult({
    required this.ok,
    required this.transcript,
    this.error,
  });

  factory EnrollmentSampleResult.fromMap(Map<dynamic, dynamic> map) {
    return EnrollmentSampleResult(
      ok: map['ok'] as bool? ?? false,
      transcript: map['transcript'] as String? ?? '',
      error: map['error'] as String?,
    );
  }
}

class VoiceEvent {
  final String type;
  final String? state;
  final String? keyword;
  final String? rawText;
  final String? text;
  final String? file;
  final String? message;
  final double? progress;
  final double? level;
  final double? rms;
  final double? score;
  final bool? vadActive;
  final bool? foregroundMode;
  final bool? requiresPin;
  final String? cardTitle;
  final String? cardSubtitle;
  final String? spokenReply;
  final PosSnapshot? snapshot;
  final int? latencyMs;

  const VoiceEvent({
    required this.type,
    this.state,
    this.keyword,
    this.rawText,
    this.text,
    this.file,
    this.message,
    this.progress,
    this.level,
    this.rms,
    this.score,
    this.vadActive,
    this.foregroundMode,
    this.requiresPin,
    this.cardTitle,
    this.cardSubtitle,
    this.spokenReply,
    this.snapshot,
    this.latencyMs,
  });

  factory VoiceEvent.fromMap(Map<dynamic, dynamic> map) {
    final snapMap = map['snapshot'] as Map<dynamic, dynamic>?;
    return VoiceEvent(
      type: map['type'] as String? ?? 'unknown',
      state: map['state'] as String?,
      keyword: map['keyword'] as String?,
      rawText: map['rawText'] as String?,
      text: map['text'] as String?,
      file: map['file'] as String?,
      message: map['message'] as String?,
      progress: (map['progress'] as num?)?.toDouble(),
      level: (map['level'] as num?)?.toDouble(),
      rms: (map['rms'] as num?)?.toDouble(),
      score: (map['score'] as num?)?.toDouble(),
      vadActive: map['vadActive'] as bool?,
      foregroundMode: map['foregroundMode'] as bool?,
      requiresPin: map['requiresPin'] as bool?,
      cardTitle: map['cardTitle'] as String?,
      cardSubtitle: map['cardSubtitle'] as String?,
      spokenReply: map['spokenReply'] as String?,
      snapshot: snapMap != null ? PosSnapshot.fromMap(snapMap) : null,
      latencyMs: (map['latencyMs'] as num?)?.toInt(),
    );
  }
}

class VoiceService {
  static const MethodChannel _channel = MethodChannel('com.nammahisab/voice');
  static const EventChannel _events = EventChannel('com.nammahisab/voice_events');

  Stream<VoiceEvent> get events => _events
      .receiveBroadcastStream()
      .map((dynamic e) => VoiceEvent.fromMap(e as Map<dynamic, dynamic>));

  Future<bool> hasPermissions() async {
    return await _channel.invokeMethod<bool>('hasPermissions') ?? false;
  }

  Future<bool> requestPermissions() async {
    return await _channel.invokeMethod<bool>('requestPermissions') ?? false;
  }

  Future<BackgroundPermissions> hasBackgroundPermissions() async {
    final res = await _channel.invokeMethod<Map<dynamic, dynamic>>('hasBackgroundPermissions');
    return BackgroundPermissions.fromMap(res ?? const {});
  }

  Future<bool> requestOverlayPermission() async {
    return await _channel.invokeMethod<bool>('requestOverlayPermission') ?? false;
  }

  Future<bool> requestBatteryExemption() async {
    return await _channel.invokeMethod<bool>('requestBatteryExemption') ?? false;
  }

  Future<ModelStatus> getModelStatus() async {
    final res = await _channel.invokeMethod<Map<dynamic, dynamic>>('getModelStatus');
    return ModelStatus.fromMap(res ?? const {});
  }

  Future<ModelActionResult> downloadModels() async {
    final res = await _channel.invokeMethod<dynamic>('downloadModels');
    return ModelActionResult.fromDynamic(res);
  }

  Future<ModelActionResult> importLocalModels({String? path}) async {
    final res = await _channel.invokeMethod<dynamic>('importLocalModels', {'path': path});
    return ModelActionResult.fromDynamic(res);
  }

  Future<bool> hasOwnerProfile() async {
    return await _channel.invokeMethod<bool>('hasOwnerProfile') ?? false;
  }

  Future<bool> resetOwnerProfile() async {
    return await _channel.invokeMethod<bool>('resetOwnerProfile') ?? false;
  }

  Future<EnrollmentSampleResult> recordEnrollmentSample(int index, {String language = 'en'}) async {
    final res = await _channel.invokeMethod<Map<dynamic, dynamic>>(
      'recordEnrollmentSample',
      {'index': index, 'language': language},
    );
    return EnrollmentSampleResult.fromMap(res ?? const {});
  }

  Future<String> getAsrLanguage() async {
    return await _channel.invokeMethod<String>('getAsrLanguage') ?? 'en';
  }

  Future<void> saveAsrLanguage(String language) async {
    await _channel.invokeMethod<bool>('saveAsrLanguage', {'language': language});
  }

  Future<bool> finalizeEnrollment() async {
    return await _channel.invokeMethod<bool>('finalizeEnrollment') ?? false;
  }

  Future<void> startShift({String language = 'en'}) async {
    await _channel.invokeMethod<bool>('startShift', {'language': language});
  }

  Future<void> setAsrLanguage(String language) async {
    await _channel.invokeMethod<bool>('setAsrLanguage', {'language': language});
  }

  Future<void> stopShift() async {
    await _channel.invokeMethod<bool>('stopShift');
  }

  Future<bool> isShiftRunning() async {
    return await _channel.invokeMethod<bool>('isShiftRunning') ?? false;
  }

  Future<PosSnapshot> getPosSnapshot() async {
    final res = await _channel.invokeMethod<Map<dynamic, dynamic>>('getPosSnapshot');
    return PosSnapshot.fromMap(res ?? const {});
  }

  Future<void> verifyOwnerPin(String pin) async {
    await _channel.invokeMethod<bool>('verifyOwnerPin', {'pin': pin});
  }

  Future<void> cancelPinAction() async {
    await _channel.invokeMethod<bool>('cancelPinAction');
  }

  Future<void> setAppForeground(bool inForeground) async {
    await _channel.invokeMethod<bool>('setAppForeground', {'inForeground': inForeground});
  }

  Future<void> speakConfirmation(
    String text, {
    bool awaitingClarification = false,
  }) async {
    await _channel.invokeMethod<bool>('speakConfirmation', {
      'text': text,
      'awaitingClarification': awaitingClarification,
    });
  }

  Future<void> addInventoryItem({
    required String name,
    required int costPrice,
    required int sellPrice,
    required int stockQty,
    required int minStock,
    String aliases = '',
  }) async {
    await _channel.invokeMethod<bool>('addInventoryItem', {
      'name': name,
      'costPrice': costPrice,
      'sellPrice': sellPrice,
      'stockQty': stockQty,
      'minStock': minStock,
      'aliases': aliases,
    });
  }

  Future<void> updateInventoryItem({
    required int id,
    required String name,
    required int costPrice,
    required int sellPrice,
    required int stockQty,
    required int minStock,
  }) async {
    await _channel.invokeMethod<bool>('updateInventoryItem', {
      'id': id,
      'name': name,
      'costPrice': costPrice,
      'sellPrice': sellPrice,
      'stockQty': stockQty,
      'minStock': minStock,
    });
  }

  Future<void> deleteInventoryItem(int id) async {
    await _channel.invokeMethod<bool>('deleteInventoryItem', {'id': id});
  }
}
