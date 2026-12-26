"""Convert FSANZ AFCD Release 3 Nutrient profiles.xlsx using openpyxl."""
import json
import sys
from pathlib import Path
import openpyxl

workbook = openpyxl.load_workbook(sys.argv[1], read_only=True, data_only=True)
columns = {4:'kcal', 7:'protein', 9:'fat', 11:'fibre', 19:'sugar', 20:'added sugar', 39:'carbs', 55:'calcium', 62:'iron', 64:'magnesium', 70:'potassium', 72:'sodium', 75:'zinc', 81:'vitamin A', 93:'vitamin B12', 96:'folate', 98:'vitamin C', 103:'vitamin D'}
foods = []
for sheet, unit in zip(workbook.worksheets[1:], ['g', 'mL']):
    header = [str(cell.value).lower() for cell in sheet[3]]
    cholesterol = next(i for i, name in enumerate(header) if 'cholesterol' in name)
    selected = columns | {cholesterol:'cholesterol'}
    for fat in ('saturated', 'monounsaturated', 'polyunsaturated', 'trans'):
        selected[next(i for i,name in enumerate(header) if name.startswith('total '+fat+' fatty') and '%t' not in name)] = fat
    for row in sheet.iter_rows(min_row=4, values_only=True):
        nutrients = {key:row[i] / {'kcal':4.184, 'trans':1000}.get(key, 1) for i,key in selected.items() if isinstance(row[i], (int,float)) and row[i] >= 0}
        foods.append({'id':f'afcd3:{row[0]}:{unit}', 'name':row[3], 'serving':'100 '+unit, 'grams' if unit == 'g' else 'ml':100, 'source':'FSANZ AFCD Release 3 · '+str(row[0]), 'nutrients':nutrients})
assert len(foods) == len(set(food['id'] for food in foods)) == 1801
out = Path(__file__).parents[1] / 'app/src/main/assets/afcd.json'
out.parent.mkdir(exist_ok=True)
out.write_text(json.dumps(foods, ensure_ascii=False, separators=(',', ':')), encoding='utf8')
