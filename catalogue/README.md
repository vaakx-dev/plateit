# Australian food catalogue

Download the Release 3 **Nutrient profiles** workbook from [FSANZ](https://www.foodstandards.gov.au/science-data/food-nutrient-databases/afcd/data-files). With Python 3.9 or newer and openpyxl installed, run this from the project root:

```sh
python catalogue/convert.py "Nutrient profiles.xlsx"
```

The script rebuilds [afcd.json](../app/src/main/assets/afcd.json). Keep the [attribution, licence and limitations](../app/src/main/assets/AFCD.txt) with the data.
