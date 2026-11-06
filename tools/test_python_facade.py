import importlib.util
import json
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location('phone_python_facade', Path(__file__).resolve().parents[1] / 'app/src/main/python/dark_lord.py')
facade = importlib.util.module_from_spec(spec)
spec.loader.exec_module(facade)


class PythonFacadeTest(unittest.TestCase):
    def test_script_error_reaches_model_with_partial_output_and_no_traceback(self):
        try:
            result = json.loads(facade.execute("print('started')\nmissing_function()", '', object()))
        except NameError:
            self.fail('Script errors escape instead of returning actionable tool output')
        self.assertEqual('started\n', result['stdout'])
        self.assertEqual('NameError', result['error']['type'])
        self.assertIn('missing_function', result['error']['message'])
        self.assertNotIn('Traceback', json.dumps(result))

    def test_corrected_code_succeeds_after_error(self):
        try:
            failed = json.loads(facade.execute('print(missing)', '', object()))
        except NameError:
            self.fail('Script errors escape instead of allowing correction')
        self.assertIn('error', failed)
        corrected = json.loads(facade.execute('print(137 * 29)', '', object()))
        self.assertEqual('3973\n', corrected['stdout'])
        self.assertNotIn('error', corrected)

    def test_error_message_is_bounded(self):
        try:
            result = json.loads(facade.execute("raise ValueError('x' * 4000)", '', object()))
        except ValueError:
            self.fail('Script errors escape instead of returning bounded diagnostics')
        self.assertLessEqual(len(result['error']['message']), 1024)


if __name__ == '__main__':
    unittest.main()
