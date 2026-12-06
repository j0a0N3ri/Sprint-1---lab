import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:iceibank_mobile/bank.dart';

void main() {
  for (final caso in ['online', 'offline', 'pendente']) {
    test('login concilia conta em cache com agencia $caso', () async {
      final salvo = jsonEncode({
        'cache': {
          '0': {
            'id': 0,
            'saldo': 100,
            'vetorAtual': [1, 0, 0],
          },
        },
        'pending': caso == 'pendente'
            ? [
                {
                  'conta': 0,
                  'tipo': 'DEPOSITO',
                  'centavos': 100,
                  'operacaoId': 'p-1',
                },
              ]
            : [],
      });
      final bank = Bank(
        load: (_) async => salvo,
        save: (_, _) async {},
        client: MockClient((req) async {
          if (req.url.path == '/auth/login') {
            return http.Response(
              jsonEncode({'login': 'ana', 'token': 'teste', 'contas': []}),
              200,
            );
          }
          if (req.url.path == '/contas') {
            if (caso == 'offline' && req.url.port == 4000) {
              throw http.ClientException('agencia indisponivel');
            }
            return http.Response('[]', 200);
          }
          return http.Response('{"erro":"inesperado"}', 404);
        }),
      );
      addTearDown(bank.dispose);
      await bank.signIn('ana', 'teste');
      if (caso == 'online') {
        expect(bank.accounts, isEmpty);
        expect(bank.cache, isEmpty);
      } else {
        expect(bank.accounts, [0]);
        expect(bank.cache[0]?['saldo'], 100);
      }
      if (caso == 'pendente') expect(bank.pending, hasLength(1));
    });
  }

  test(
    'poll atualiza saldo alterado por outro cliente sem operacao pendente',
    () async {
      var saldo = 100;
      final bank = Bank(
        load: (_) async => null,
        save: (_, _) async {},
        client: MockClient((req) async {
          final agencia = req.url.port - 4000;
          final Object corpo = switch (req.url.path) {
            '/auth/login' => {
              'login': 'ana',
              'token': 'teste',
              'contas': [0],
            },
            '/contas' =>
              agencia == 0
                  ? [
                      {'id': 0, 'saldo': saldo},
                    ]
                  : [],
            '/contas/0' => {
              'id': 0,
              'saldo': saldo,
              'vetorAtual': [2, 0, 0],
            },
            '/bully/lider' => {'idAgencia': agencia, 'liderAtual': 2},
            _ => {'erro': 'inesperado'},
          };
          return http.Response(jsonEncode(corpo), 200);
        }),
      );
      addTearDown(bank.dispose);
      await bank.signIn('ana', 'teste');
      await bank.refreshAccount();
      expect(bank.provisionalCents, 10000);
      saldo = 125;
      await bank.poll();
      expect(bank.pending, isEmpty);
      expect(bank.provisionalCents, 12500);
    },
  );
}
