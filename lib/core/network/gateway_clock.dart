abstract interface class GatewayClock {
  DateTime now();

  Future<void> sleep(Duration duration);
}

class SystemGatewayClock implements GatewayClock {
  const SystemGatewayClock();

  @override
  DateTime now() => DateTime.now();

  @override
  Future<void> sleep(Duration duration) => Future<void>.delayed(duration);
}
