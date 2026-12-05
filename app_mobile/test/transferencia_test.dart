import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:iceibank_mobile/bank.dart';

void main() {
  test(
    'aguarda 2PC demorado e mostra aborto 422 sem enfileirar transferencia',
    () async {
      var saldo = 1000;
      var abortar = false;
      var semResposta = false;
      Map<String, dynamic> conta() => {
        'id': 0,
        'saldo': saldo,
        'vetorAtual': [1, 0, 0],
      };
      http.Response resposta(Object body, [int status = 200]) =>
          http.Response(jsonEncode(body), status);
      final bank = Bank(
        load: (_) async => null,
        save: (_, _) async {},
        client: MockClient((request) async {
          final agency = request.url.port - 4000;
          switch (request.url.path) {
            case '/auth/login':
              return resposta({
                'login': 'ana',
                'token': 'teste',
                'contas': [0],
              });
            case '/contas':
              return resposta(agency == 0 ? [conta()] : []);
            case '/contas/0':
              return resposta(conta());
            case '/bully/lider':
              return resposta({'idAgencia': agency, 'liderAtual': 2});
            case '/transferencias':
              if (semResposta) throw http.ClientException('Conexão perdida');
              if (abortar) {
                return resposta({
                  'resultado': 'ABORT',
                  'erro': 'Transferência abortada: saldo insuficiente.',
                }, 422);
              }
              await Future<void>.delayed(const Duration(milliseconds: 2200));
              saldo -= 100;
              return resposta({
                'resultado': 'COMMIT',
                'mensagem': 'Transferência confirmada.',
              });
            default:
              return resposta({'erro': 'Rota inesperada'}, 404);
          }
        }),
      );
      addTearDown(bank.dispose);
      await bank.signIn('ana', 'senha123');
      await bank.write('TRANSFERENCIA', 10000, destination: 1);
      expect(bank.notice, 'Transferência confirmada.');
      expect(bank.provisionalCents, 90000);
      expect(bank.pending, isEmpty);

      abortar = true;
      await bank.action(
        () => bank.write('TRANSFERENCIA', 10000, destination: 1),
      );
      expect(
        bank.notice,
        contains('Transferência abortada: saldo insuficiente.'),
      );
      expect(saldo, 900);
      expect(bank.pending, isEmpty);

      semResposta = true;
      await bank.action(
        () => bank.write('TRANSFERENCIA', 10000, destination: 1),
      );
      expect(bank.notice, contains('Consulte os saldos antes de repetir'));
      expect(bank.pending, isEmpty);
    },
  );
}
