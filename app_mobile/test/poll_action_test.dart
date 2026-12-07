import 'dart:async';
import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:iceibank_mobile/bank.dart';

void main() {
  test(
    'confirmacao de usuario aguarda consulta em vez de ser descartada',
    () async {
      final entrou = Completer<void>();
      final liberar = Completer<void>();
      var saldo = 100;
      var bloquear = false;
      var operacoes = 0;
      Map<String, dynamic> snapshot() => {
        'id': 0,
        'saldo': saldo,
        'vetorAtual': [1, 0, 0],
      };
      final bank = Bank(
        load: (_) async => null,
        save: (_, _) async {},
        client: MockClient((req) async {
          final agencia = req.url.port - 4000;
          Object corpo;
          switch (req.url.path) {
            case '/auth/login':
              corpo = {
                'login': 'ana',
                'token': 'teste',
                'contas': [0],
              };
            case '/contas':
              corpo = agencia == 0 ? [snapshot()] : [];
            case '/bully/lider':
              corpo = {'idAgencia': agencia, 'liderAtual': 2};
            case '/contas/0':
              if (bloquear) {
                bloquear = false;
                entrou.complete();
                await liberar.future;
              }
              corpo = snapshot();
            case '/contas/0/sincronizar':
              operacoes++;
              saldo += 25;
              corpo = snapshot();
            default:
              throw StateError('Rota inesperada');
          }
          return http.Response(jsonEncode(corpo), 200);
        }),
      );
      addTearDown(bank.dispose);
      await bank.signIn('ana', 'teste');
      await bank.refreshAccount();
      bloquear = true;
      final polling = bank.poll();
      await entrou.future;
      expect(bank.busy, isTrue);
      final confirmacao = bank.action(() => bank.write('DEPOSITO', 2500));
      expect(operacoes, 0);
      liberar.complete();
      await polling;
      await confirmacao;
      expect(operacoes, 1);
      expect(bank.provisionalCents, 12500);
      expect(bank.pending, isEmpty);
    },
  );
}
