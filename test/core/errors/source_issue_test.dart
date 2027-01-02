import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/errors/source_issue.dart';

void main() {
  test('SourceIssue factories map kinds and actions', () {
    final network = SourceIssue.network('超时', sourceId: 'kuwo');
    expect(network.kind, IssueKind.network);
    expect(network.sourceId, 'kuwo');
    expect(network.retryable, isTrue);
    expect(network.actions, [IssueAction.retry]);
    expect(network, isA<AppException>());

    final rateLimited = SourceIssue.rateLimited('风控', statusCode: 429);
    expect(rateLimited.kind, IssueKind.rateLimited);
    expect(rateLimited.statusCode, 429);
    expect(rateLimited.retryable, isFalse);
    expect(rateLimited.actions, [IssueAction.switchSource]);

    final auth = SourceIssue.auth('未登录', statusCode: 401);
    expect(auth.kind, IssueKind.auth);
    expect(auth.actions, [IssueAction.login]);

    final cancelled = SourceIssue.cancelled(sourceId: 'bilibili');
    expect(cancelled.kind, IssueKind.cancelled);
    expect(cancelled.retryable, isFalse);
  });

  test('SourceIssue toString contains useful context but not cause', () {
    final issue = SourceIssue(
      kind: IssueKind.parse,
      message: '字段缺失',
      sourceId: 'demo',
      statusCode: 200,
      cause: StateError('secret-token-value'),
    );
    final text = issue.toString();
    expect(text, contains('parse'));
    expect(text, contains('demo'));
    expect(text, contains('200'));
    expect(text, isNot(contains('secret-token-value')));
  });

  test('Notice carries optional issue and severity', () {
    final issue = SourceIssue.unsupported('平台不支持');
    final notice = Notice(
      title: '提示',
      message: '当前平台不支持画中画',
      severity: NoticeSeverity.warning,
      issue: issue,
    );
    expect(notice.severity, NoticeSeverity.warning);
    expect(notice.issue, same(issue));
  });
}
