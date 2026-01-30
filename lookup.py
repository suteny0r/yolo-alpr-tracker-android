import requests

VIN = "1GNSKBKC8GR202104"  # example VIN
url = f"https://vpic.nhtsa.dot.gov/api/vehicles/DecodeVinValues/{VIN}?format=json"

response = requests.get(url, timeout=10)
response.raise_for_status()

data = response.json()

# NHTSA returns a list with one result
result = data["Results"][0]

# Extract commonly useful fields
vehicle_info = {
    "VIN": result.get("VIN"),
    "Make": result.get("Make"),
    "Model": result.get("Model"),
    "ModelYear": result.get("ModelYear"),
    "BodyClass": result.get("BodyClass"),
    "EngineCylinders": result.get("EngineCylinders"),
    "EngineDisplacementL": result.get("DisplacementL"),
    "FuelType": result.get("FuelTypePrimary"),
    "DriveType": result.get("DriveType"),
    "PlantCountry": result.get("PlantCountry"),
}

for k, v in vehicle_info.items():
    print(f"{k}: {v}")
