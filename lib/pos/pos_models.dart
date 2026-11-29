class PosTransaction {
  final int id;
  final String summary;
  final String itemsDesc;
  final int totalRupees;
  final int profitRupees;
  final String paymentMode;
  final String customerName;
  final int timestampMs;

  const PosTransaction({
    required this.id,
    required this.summary,
    required this.itemsDesc,
    required this.totalRupees,
    required this.profitRupees,
    required this.paymentMode,
    required this.customerName,
    required this.timestampMs,
  });

  factory PosTransaction.fromMap(Map<dynamic, dynamic> map) {
    return PosTransaction(
      id: (map['id'] as num?)?.toInt() ?? 0,
      summary: map['summary'] as String? ?? '',
      itemsDesc: map['itemsDesc'] as String? ?? '',
      totalRupees: (map['totalRupees'] as num?)?.toInt() ?? 0,
      profitRupees: (map['profitRupees'] as num?)?.toInt() ?? 0,
      paymentMode: map['paymentMode'] as String? ?? 'CASH',
      customerName: map['customerName'] as String? ?? '',
      timestampMs: (map['timestampMs'] as num?)?.toInt() ?? 0,
    );
  }
}

class PosInventoryItem {
  final int id;
  final String name;
  final int costPriceRupees;
  final int sellPriceRupees;
  final int stockQty;
  final int minStockThreshold;
  final bool isLowStock;

  const PosInventoryItem({
    required this.id,
    required this.name,
    required this.costPriceRupees,
    required this.sellPriceRupees,
    required this.stockQty,
    required this.minStockThreshold,
    required this.isLowStock,
  });

  factory PosInventoryItem.fromMap(Map<dynamic, dynamic> map) {
    return PosInventoryItem(
      id: (map['id'] as num?)?.toInt() ?? 0,
      name: map['name'] as String? ?? '',
      costPriceRupees: (map['costPriceRupees'] as num?)?.toInt() ?? 0,
      sellPriceRupees: (map['sellPriceRupees'] as num?)?.toInt() ?? 0,
      stockQty: (map['stockQty'] as num?)?.toInt() ?? 0,
      minStockThreshold: (map['minStockThreshold'] as num?)?.toInt() ?? 0,
      isLowStock: map['isLowStock'] as bool? ?? false,
    );
  }
}

class PosCreditCustomer {
  final String name;
  final int balanceRupees;

  const PosCreditCustomer({
    required this.name,
    required this.balanceRupees,
  });

  factory PosCreditCustomer.fromMap(Map<dynamic, dynamic> map) {
    return PosCreditCustomer(
      name: map['name'] as String? ?? '',
      balanceRupees: (map['balanceRupees'] as num?)?.toInt() ?? 0,
    );
  }
}

class PosSnapshot {
  final int todayRevenue;
  final int todayProfit;
  final int cashTotal;
  final int upiTotal;
  final int pendingCreditTotal;
  final List<PosTransaction> transactions;
  final List<PosInventoryItem> inventory;
  final List<PosCreditCustomer> credits;

  const PosSnapshot({
    this.todayRevenue = 0,
    this.todayProfit = 0,
    this.cashTotal = 0,
    this.upiTotal = 0,
    this.pendingCreditTotal = 0,
    this.transactions = const [],
    this.inventory = const [],
    this.credits = const [],
  });

  factory PosSnapshot.fromMap(Map<dynamic, dynamic> map) {
    final txList = (map['transactions'] as List<dynamic>? ?? [])
        .whereType<Map<dynamic, dynamic>>()
        .map(PosTransaction.fromMap)
        .toList();
    final invList = (map['inventory'] as List<dynamic>? ?? [])
        .whereType<Map<dynamic, dynamic>>()
        .map(PosInventoryItem.fromMap)
        .toList();
    final credList = (map['credits'] as List<dynamic>? ?? [])
        .whereType<Map<dynamic, dynamic>>()
        .map(PosCreditCustomer.fromMap)
        .toList();
    return PosSnapshot(
      todayRevenue: (map['todayRevenue'] as num?)?.toInt() ?? 0,
      todayProfit: (map['todayProfit'] as num?)?.toInt() ?? 0,
      cashTotal: (map['cashTotal'] as num?)?.toInt() ?? 0,
      upiTotal: (map['upiTotal'] as num?)?.toInt() ?? 0,
      pendingCreditTotal: (map['pendingCreditTotal'] as num?)?.toInt() ?? 0,
      transactions: txList,
      inventory: invList,
      credits: credList,
    );
  }
}
