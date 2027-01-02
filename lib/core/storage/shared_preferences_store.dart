import 'package:shared_preferences/shared_preferences.dart';

import 'key_value_store.dart';

class SharedPreferencesStore implements KeyValueStore {
  SharedPreferencesStore(this._preferences);

  factory SharedPreferencesStore.create() {
    return SharedPreferencesStore(SharedPreferencesAsync());
  }

  final SharedPreferencesAsync _preferences;

  @override
  Future<String?> getString(String key) async {
    try {
      return await _preferences.getString(key);
    } on TypeError {
      return null;
    }
  }

  @override
  Future<int?> getInt(String key) async {
    try {
      return await _preferences.getInt(key);
    } on TypeError {
      return null;
    }
  }

  @override
  Future<void> setString(String key, String value) {
    return _preferences.setString(key, value);
  }

  @override
  Future<void> setInt(String key, int value) {
    return _preferences.setInt(key, value);
  }

  @override
  Future<void> remove(String key) {
    return _preferences.remove(key);
  }
}
